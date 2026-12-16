#include <assert.h>
#include <stdio.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/time.h>
#include <unistd.h>
#include "params.h"
#include "desync.h"

static void check_datagram(int tx, int rx, struct sockaddr_in *addr,
        int size, int padding, int version, int expected_padding)
{
    char original[1500], received[1600];
    memset(original, 0x5a, sizeof(original));
    if (version) {
        original[0] = (char)(version == 2 ? 0xd3 : version == 3 ? 0xe3 : 0xc3);
        const char v1[4] = {0, 0, 0, 1};
        const char v2[4] = {0x6b, 0x33, 0x43, (char)0xcf};
        memcpy(original + 1, version == 2 ? v2 : v1, 4);
    }
    struct desync_params dp = {.udp_pad = padding};
    assert(desync_udp(tx, original, size, (struct sockaddr *)addr, &dp) == size);
    ssize_t n = recv(rx, received, sizeof(received), 0);
    assert(n == size + expected_padding);
    assert(!memcmp(received, original, size));
    for (int i = size; i < n; i++) assert(received[i] == 0);
}

static void check_combined_fakes(int tx, int rx, struct sockaddr_in *addr, bool use_tail)
{
    char original[1250], fake[1200], tail[1200], received[1600];
    memset(original, 0x5a, sizeof(original));
    original[0] = (char)0xc3;
    memcpy(original + 1, "\0\0\0\1", 4);
    memset(fake, 0x7a, sizeof(fake));
    memset(tail, 0x6b, sizeof(tail));
    struct desync_params dp = {.udp_fake_count = 4, .ttl = 64,
        .fake_data = {.data = fake, .size = sizeof(fake)}, .udp_grease = !use_tail, .udp_pad = 32};
    if (use_tail) dp.udp_fake_tail = (struct packet){.data = tail, .size = sizeof(tail)};
    assert(desync_udp(tx, original, sizeof(original), (struct sockaddr *)addr, &dp) == sizeof(original));
    for (int i = 0; i < 4; i++) {
        assert(recv(rx, received, sizeof(received), 0) == sizeof(fake));
        assert(!memcmp(received, fake, sizeof(fake)));
    }
    if (use_tail) {
        assert(recv(rx, received, sizeof(received), 0) == sizeof(tail));
        assert(!memcmp(received, tail, sizeof(tail)));
    } else {
        assert(recv(rx, received, sizeof(received), 0) == sizeof(original));
        assert(received[0] == original[0] && !memcmp(received + 1, "\x1a\x2a\x3a\x4a", 4));
        assert(!memcmp(received + 5, original + 5, sizeof(original) - 5));
    }
    assert(recv(rx, received, sizeof(received), 0) == sizeof(original) + 32);
    assert(!memcmp(received, original, sizeof(original)));
    for (int i = sizeof(original); i < sizeof(original) + 32; i++) assert(received[i] == 0);
    if (use_tail) {
        // The exact combined recipe must not inject fixture packets into later application datagrams.
        assert(desync_udp(tx, "data", 4, (struct sockaddr *)addr, &dp) == 4);
        assert(recv(rx, received, sizeof(received), 0) == 4 && !memcmp(received, "data", 4));
        assert(recv(rx, received, sizeof(received), MSG_DONTWAIT) == -1);
    }
}

int main(void)
{
    params.def_ttl = 64;
    int rx = socket(AF_INET, SOCK_DGRAM, 0), tx = socket(AF_INET, SOCK_DGRAM, 0);
    assert(rx >= 0 && tx >= 0);
    struct sockaddr_in addr = {.sin_family = AF_INET, .sin_addr.s_addr = htonl(INADDR_LOOPBACK)};
    assert(bind(rx, (struct sockaddr *)&addr, sizeof(addr)) == 0);
    socklen_t length = sizeof(addr);
    assert(getsockname(rx, (struct sockaddr *)&addr, &length) == 0);
    assert(connect(tx, (struct sockaddr *)&addr, sizeof(addr)) == 0);
    struct timeval timeout = {.tv_sec = 1};
    assert(setsockopt(rx, SOL_SOCKET, SO_RCVTIMEO, &timeout, sizeof(timeout)) == 0);
    check_datagram(tx, rx, &addr, 1250, 32, 1, 32);
    check_datagram(tx, rx, &addr, 1250, 32, 2, 32);
    check_datagram(tx, rx, &addr, 1250, 32, 3, 0);
    check_datagram(tx, rx, &addr, 1300, 128, 1, 128);
    check_datagram(tx, rx, &addr, 1199, 32, 1, 0);
    check_datagram(tx, rx, &addr, 1301, 32, 1, 0);
    check_datagram(tx, rx, &addr, 1250, 32, 0, 0);
    check_datagram(tx, rx, &addr, 1250, 0, 1, 0);
    check_combined_fakes(tx, rx, &addr, false);
    check_combined_fakes(tx, rx, &addr, true);
    close(tx); close(rx);
    puts("PASS: 8 UDP padding checks; ordered 4 fakes + GREASE or tail fixture; application datagrams unchanged");
    return 0;
}
