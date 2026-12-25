# Google's address, in a network of its own: what a container sends there is then forwarded, as on a real
# machine, and not delivered to this one. And the second disk.
set -e
ip netns add google
ip link add to-google type veth peer name here netns google
ip addr add 169.254.169.253/30 dev to-google && ip link set to-google up
ip -n google addr add 169.254.169.254/30 dev here && ip -n google link set here up
ip -n google route add default via 169.254.169.253
truncate -s 12G /disk/disk.img
mkdir -p /dev/disk/by-id && ln -sf "$(losetup -f --show /disk/disk.img)" /dev/disk/by-id/google-cka-data
exec ip netns exec google python3 -I /google/google.py
