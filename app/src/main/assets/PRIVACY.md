AnotherByeDPI privacy policy

Effective 17 December 2026 · Nonmant

What happens when you connect

You choose which services to start. Both can run in the background. Stop either one in the app or from its notification. The app uses notifications to show service status. You can decline notification permission and still use the controls in the app.

Local VPN

Connect YouTube asks Android to route network traffic from all other apps through a local VPN. The app processes packets, destination addresses, ports and DNS requests on your device to forward traffic and change how some connections are sent. It does not hide your public IP or add a remote VPN server. Websites and services receive your connections and their usual request data. Your network provider can still see connection information.

The app sends DNS queries it resolves, including a startup lookup for example.com, over HTTPS to Cloudflare or Google. The resolver receives the domain names you request and your public IP address. Other apps may use their own DNS services.

Telegram proxy

The proxy listens on this device only. It relays Telegram connection data and encrypted messages to Telegram over secure WebSockets. Telegram receives your IP address and the traffic needed to deliver its service. The app does not read message contents or ask for Telegram credentials.

Connect proxy to Telegram passes the local address, port and generated proxy secret to the app that opens the Telegram link. Choose a trusted Telegram client. That client may save the configuration until you delete it in its proxy settings.

Storage and control

The developer receives no traffic, logs or analytics from the app. There are no advertising or analytics SDKs. Packet buffers and traffic counters are temporary. Local diagnostics can contain connection details, errors and byte counts. The app resets its VPN log files at the next VPN start. Android manages its own system logs separately.

The proxy secret, port and app files remain on your device until you clear app storage or uninstall. Either action deletes the app's local data. Remove the saved proxy in Telegram separately. Connecting again after clearing storage creates a new secret. Cloudflare, Google, Telegram and the services you visit control their own retention and deletion practices.

Questions and changes

You can stop processing by disconnecting. For help with access, correction or deletion, contact Nonmant through the support address in the store listing or open an issue at https://github.com/Nonmant/AnotherByeDPI/issues. Issues are public. Never post credentials, proxy links or private logs.

We will announce policy changes in the app's release notes and update the effective date here and in the published policy.
