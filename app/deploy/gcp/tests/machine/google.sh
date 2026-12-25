# Google's address, in a network of its own: what a container sends there is then forwarded, as on a real
# machine, and not delivered to this one. And the second disk.
set -e
ip netns add google
ip link add to-google type veth peer name here netns google
ip addr add 169.254.169.253/30 dev to-google && ip link set to-google up
ip -n google addr add 169.254.169.254/30 dev here && ip -n google link set here up
ip -n google route add default via 169.254.169.253
[ -e /disk/disk.img ] || truncate -s 12G /disk/disk.img
# A container's /dev has only the loop devices its host had when it started.
for n in {0..63}; do [ -e /dev/loop$n ] || mknod /dev/loop$n b 7 $n; done
for old in $(losetup -nO NAME -j /disk/disk.img); do losetup -d "$old"; done   # from before a restart
loop=$(losetup -f --show /disk/disk.img)
mkdir -p /dev/disk/by-id && ln -sf "$loop" /dev/disk/by-id/google-cka-data
exec ip netns exec google python3 -I /google/google.py
