# The virtual router's container. vm.ps1 builds it, with the folder holding the two
# OpenWrt downloads as context and this folder as context "scripts".
FROM alpine:3.25
RUN apk add --no-cache qemu-system-aarch64 openssh-client
COPY openwrt-21.02.7-armvirt-64-Image /vm/Image
COPY openwrt-21.02.7-armvirt-64-rootfs-ext4.img.gz /vm/rootfs.img.gz
COPY --from=scripts start.sh /vm/start.sh
COPY --from=scripts ssh_config /root/.ssh/config
CMD ["sh", "/vm/start.sh"]
