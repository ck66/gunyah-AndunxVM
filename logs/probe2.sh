#!/system/bin/sh
U=/data/user/0/com.gunyah.andnuxvm/files/gunyahvm
B=$U/unixnu-bin
export LD_LIBRARY_PATH=$B/lib:$U/work
ulimit -l unlimited 2>/dev/null
[ -w /sys/kernel/mm/transparent_hugepage/enabled ] && echo madvise > /sys/kernel/mm/transparent_hugepage/enabled
[ -w /sys/kernel/mm/transparent_hugepage/defrag ] && echo always > /sys/kernel/mm/transparent_hugepage/defrag
for f in /sys/kernel/mm/transparent_hugepage/hugepages-*/enabled; do [ -w "$f" ] && echo madvise > "$f"; done
echo 1 > /proc/sys/vm/compact_unevictable_allowed 2>/dev/null
echo 655300 > /proc/sys/vm/max_map_count 2>/dev/null
echo PROBE2_START_1206 > /dev/kmsg
cd $B
timeout -k 5 90 ./crosvm run edk2-gunyah.fd --name probe2 --mem 2048 --cpus 4 \
  --hypervisor gunyah --disable-sandbox --no-balloon \
  --protected-vm-pseudo-unprotected --prepare-lend-mthp-mode single --hugepages \
  --pflash $U/work/vars-clean.fd,block_size=262144 \
  --block path=/data/media/0/AndnuxVM/disks/linux-disk.qcow2,bootindex=3 \
  --serial type=stdout,num=1,hardware=sbsa
echo "EXIT=$?"
dmesg | sed -n '/PROBE2_START_1206/,$p' > /data/local/tmp/probe2-dmesg.log
echo DMESG_DONE
