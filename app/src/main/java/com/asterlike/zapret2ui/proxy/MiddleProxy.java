package com.asterlike.zapret2ui.proxy;

import java.io.*;
import java.net.*;
import java.nio.*;
import java.security.*;
import java.util.*;
import java.util.zip.CRC32;
import javax.crypto.*;
import javax.crypto.spec.*;

/** Telegram ME transport; adapted from alexbers/mtprotoproxy (MIT, bundled notice). */
public final class MiddleProxy implements Closeable {
    private static final int NONCE=0x7acb87aa, HANDSHAKE=0x7682eef5;
    private static final int REQUEST=0x36cef1ee, ANSWER=0x4403da0d, ACK=0x3bac409b, CLOSE=0x5eb634a2;
    private static final int ABRIDGED=0xefefefef, INTERMEDIATE=0xeeeeeeee, PADDED=0xdddddddd;
    private static final int MAX_FRAME=4*1024*1024+128;
    private final Socket socket;
    private final int protocol;
    private final byte[] tag, clientAddress, proxyAddress;
    private final long connectionId=new SecureRandom().nextLong();
    private final DataInputStream input;
    private final OutputStream output;
    private final Cipher encrypt;
    private int readSequence=-1, writeSequence=-1;

    public MiddleProxy(Socket socket, byte[] bootstrap, InetSocketAddress egress,
                       InetSocketAddress client, int protocol, byte[] tag) throws Exception {
        if(bootstrap.length<128 || (tag.length!=0 && tag.length!=16))throw new IllegalArgumentException("ME configuration");
        if(protocol!=ABRIDGED && protocol!=INTERMEDIATE && protocol!=PADDED)throw new IllegalArgumentException("MTProto transport");
        if(socket.getInetAddress().getAddress().length!=4 || egress.getAddress().getAddress().length!=4)
            throw new IOException("ME currently requires IPv4");
        this.socket=socket;this.protocol=protocol;this.tag=tag.clone();
        clientAddress=mapped(client);proxyAddress=mapped(egress);
        socket.setSoTimeout(8000);socket.setTcpNoDelay(true);socket.setKeepAlive(true);
        byte[] mine=new byte[16];new SecureRandom().nextBytes(mine);
        int timestamp=(int)(System.currentTimeMillis()/1000),selector=le(bootstrap).getInt();
        OutputStream wire=socket.getOutputStream();
        wire.write(frame(-2,join(i32(NONCE),i32(selector),i32(1),i32(timestamp),mine)));wire.flush();
        byte[] response=readFrame(new DataInputStream(socket.getInputStream()),-2);
        if(response.length!=32 || le(response).getInt()!=NONCE || le(response).getInt(4)!=selector ||
           le(response).getInt(8)!=1 || Math.abs((long)le(response).getInt(12)-timestamp)>30)
            throw new IOException("ME nonce rejected");
        byte[] theirs=Arrays.copyOfRange(response,16,32);
        byte[] serverIp=reverse(socket.getInetAddress().getAddress()),clientIp=reverse(egress.getAddress().getAddress());
        encrypt=cipher(Cipher.ENCRYPT_MODE,derive(theirs,mine,timestamp,serverIp,egress.getPort(),"CLIENT",clientIp,socket.getPort(),bootstrap));
        Cipher decrypt=cipher(Cipher.DECRYPT_MODE,derive(theirs,mine,timestamp,serverIp,egress.getPort(),"SERVER",clientIp,socket.getPort(),bootstrap));
        input=new DataInputStream(new CipherInputStream(socket.getInputStream(),decrypt));output=wire;
        byte[] sender=join(clientIp,i16(egress.getPort()),i16(1),i32(timestamp));
        byte[] peer=join(serverIp,i16(socket.getPort()),i16(0),i32(0));
        writeRpc(join(i32(HANDSHAKE),i32(0),sender,peer));
        byte[] handshake=readRpc();
        if(handshake.length!=32 || le(handshake).getInt()!=HANDSHAKE || le(handshake).getInt(4)!=0 ||
           !Arrays.equals(sender,Arrays.copyOfRange(handshake,20,32)))throw new IOException("ME handshake rejected");
        socket.setSoTimeout(300000);
    }

    /** One complete plaintext client transport packet, including its length/quick-ack flag. */
    public void send(byte[] packet) throws Exception {
        int header,length;boolean quick;
        if(protocol==ABRIDGED){
            if(packet.length<1)throw new IOException("Empty packet");
            int first=packet[0]&255;quick=(first&128)!=0;
            if((first&127)==127){if(packet.length<4)throw new IOException("Short packet");header=4;length=((packet[1]&255)|((packet[2]&255)<<8)|((packet[3]&255)<<16))*4;}
            else{header=1;length=(first&127)*4;}
        }else{
            if(packet.length<4)throw new IOException("Short packet");
            int raw=le(packet).getInt();quick=raw<0;header=4;length=raw&0x7fffffff;
        }
        if(length<=0 || length>MAX_FRAME-128 || (long)header+length!=packet.length)throw new IOException("Invalid packet length");
        int aligned=protocol==PADDED?length&~3:length;
        if(aligned==0 || aligned%4!=0)throw new IOException("Unaligned packet");
        byte[] payload=Arrays.copyOfRange(packet,header,header+aligned);
        int flags=0x21000 | (protocol==ABRIDGED?0x40000000:0x20000000);
        if(protocol==PADDED)flags|=0x08000000;
        if(quick)flags|=0x80000000;
        if(payload.length>=8 && le(payload).getLong()==0)flags|=2;
        if(tag.length==16)flags|=8;
        byte[] extra=tag.length==16?join(i32(24),i32(0xdb1e26ae),new byte[]{16},tag,new byte[3]):new byte[0];
        writeRpc(join(i32(REQUEST),i32(flags),i64(connectionId),clientAddress,proxyAddress,extra,payload));
    }

    /** Restores the client's transport framing, including simple acknowledgements. */
    public byte[] receive() throws Exception {
        while(true){
            byte[] data=readRpc();
            if(data.length<4)throw new IOException("Short ME response");
            int type=le(data).getInt();
            if(type==0x5730a2df && data.length==12){writeRpc(join(i32(0x8430eaa7),Arrays.copyOfRange(data,4,12)));continue;}
            if(type==ANSWER){
                if(data.length<16 || le(data).getLong(8)!=connectionId)throw new IOException("ME connection mismatch");
                byte[] payload=Arrays.copyOfRange(data,16,data.length);
                if(payload.length==0 || payload.length%4!=0)throw new IOException("ME payload length");
                if(protocol!=ABRIDGED)return join(i32(payload.length),payload);
                int words=payload.length/4;
                byte[] prefix=words<127?new byte[]{(byte)words}:new byte[]{127,(byte)words,(byte)(words>>>8),(byte)(words>>>16)};
                return join(prefix,payload);
            }
            if(type==ACK){
                if(data.length!=16 || le(data).getLong(4)!=connectionId)throw new IOException("ME acknowledgement mismatch");
                byte[] ack=Arrays.copyOfRange(data,12,16);return protocol==ABRIDGED?reverse(ack):ack;
            }
            if(type==CLOSE && data.length==12 && le(data).getLong(4)==connectionId)return null;
            if(type==0x8430eaa7 && data.length==12)continue;
            throw new IOException("Unexpected ME response");
        }
    }
    private synchronized void writeRpc(byte[] payload) throws Exception {
        byte[] message=frame(writeSequence++,payload);int length=(message.length+15)/16*16;
        byte[] padded=Arrays.copyOf(message,length);
        for(int i=message.length;i<length;i+=4)padded[i]=4;
        output.write(encrypt.update(padded));output.flush();
    }
    private byte[] readRpc() throws Exception {return readFrame(input,readSequence++);}
    public void close() throws IOException {socket.close();}

    static ByteBuffer le(byte[] b){return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);}
    static byte[] i32(int n){return le(new byte[4]).putInt(n).array();}
    static byte[] i64(long n){return le(new byte[8]).putLong(n).array();}
    static byte[] i16(int n){return new byte[]{(byte)n,(byte)(n>>>8)};}
    static byte[] reverse(byte[] b){byte[] r=b.clone();for(int i=0;i<r.length/2;i++){byte t=r[i];r[i]=r[r.length-1-i];r[r.length-1-i]=t;}return r;}
    static byte[] join(byte[]... parts)throws IOException {ByteArrayOutputStream out=new ByteArrayOutputStream();for(byte[] p:parts)out.write(p);return out.toByteArray();}
    private static byte[] mapped(InetSocketAddress address)throws IOException {
        byte[] ip=address.getAddress().getAddress();
        return join(ip.length==4?join(new byte[10],new byte[]{-1,-1},ip):ip,i32(address.getPort()));
    }
    static byte[] frame(int seq,byte[] payload){
        ByteBuffer b=le(new byte[payload.length+12]);b.putInt(b.capacity()).putInt(seq).put(payload);
        CRC32 crc=new CRC32();crc.update(b.array(),0,b.position());b.putInt((int)crc.getValue());return b.array();
    }
    static byte[] readFrame(DataInputStream in,int seq)throws IOException {
        byte[] head=new byte[4];int length,padding=0;
        do{in.readFully(head);length=le(head).getInt();if(++padding>1024)throw new IOException("ME padding limit");}while(length==4);
        if(length<12 || length>MAX_FRAME || length%4!=0)throw new IOException("ME frame length");
        byte[] frame=new byte[length];System.arraycopy(head,0,frame,0,4);in.readFully(frame,4,length-4);
        CRC32 crc=new CRC32();crc.update(frame,0,length-4);
        if(le(frame).getInt(4)!=seq || le(frame).getInt(length-4)!=(int)crc.getValue())throw new IOException("ME frame sequence or checksum");
        return Arrays.copyOfRange(frame,8,length-4);
    }
    static byte[][] derive(byte[] serverNonce,byte[] clientNonce,int timestamp,byte[] serverIp,int clientPort,
                           String purpose,byte[] clientIp,int serverPort,byte[] bootstrap)throws Exception {
        byte[] material=join(serverNonce,clientNonce,i32(timestamp),serverIp,i16(clientPort),purpose.getBytes("US-ASCII"),clientIp,i16(serverPort),bootstrap,serverNonce,clientNonce);
        byte[] md5=MessageDigest.getInstance("MD5").digest(Arrays.copyOfRange(material,1,material.length));
        byte[] key=join(Arrays.copyOf(md5,12),MessageDigest.getInstance("SHA-1").digest(material));
        return new byte[][]{key,MessageDigest.getInstance("MD5").digest(Arrays.copyOfRange(material,2,material.length))};
    }
    private static Cipher cipher(int mode,byte[][] keys)throws Exception {
        Cipher c=Cipher.getInstance("AES/CBC/NoPadding");c.init(mode,new SecretKeySpec(keys[0],"AES"),new IvParameterSpec(keys[1]));return c;
    }
}
