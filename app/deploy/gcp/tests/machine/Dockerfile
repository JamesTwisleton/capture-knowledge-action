# Stands in for the machine Google makes: Debian with systemd and a second disk, beside a made-up Google.
FROM debian:13.3
RUN apt-get -qq update && apt-get -qq install -y systemd systemd-sysv ca-certificates curl e2fsprogs iproute2 openssl python3 >/dev/null
RUN mkdir /google && cd /google \
 && openssl req -x509 -newkey rsa:2048 -nodes -days 3650 -subj /CN=made-up -keyout key.pem -out cert.pem 2>/dev/null \
      -addext "subjectAltName=DNS:secretmanager.googleapis.com,DNS:storage.googleapis.com,DNS:monitoring.googleapis.com" \
 && cp cert.pem /usr/local/share/ca-certificates/made-up.crt && update-ca-certificates >/dev/null 2>&1
COPY google.py google.sh /google/
COPY google.service /etc/systemd/system/
RUN systemctl enable google.service && systemctl mask systemd-resolved systemd-networkd 2>/dev/null
# Docker's Debian forbids packages to start their services. Google's does not.
RUN rm -f /usr/sbin/policy-rc.d
CMD ["/sbin/init"]
