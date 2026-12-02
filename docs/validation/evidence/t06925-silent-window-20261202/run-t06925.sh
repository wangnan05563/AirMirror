#!/bin/bash
# T06925 腿D-v4（AVD API24）：静默窗跨过投屏码有效期后，同一发送端进程换码恢复。
# Owner 裁决（2026-12-02）：允许发送端换码；不再要求“零人工换码”。
# 纪律：阶段中途不 force-stop 接收端；取码只用 uiautomator dump，取完即删。
set -u
DEV=emulator-5554
ADB=/e/Android/sdk/platform-tools/adb.exe
JAVA_BIN=/e/Android/jdk17/jdk-17.0.20.1+1/bin/java
ROOT=/d/code/otherProjects/AirMirror
cd "$ROOT" || exit 1
export MSYS_NO_PATHCONV=1
OUT=.scratch/t06925-legD4-avd
rm -rf "$OUT"; mkdir -p "$OUT"
cp -r release/build/pc-client/install/pc-client/lib "$OUT/lib" || { echo "复制 PC 依赖失败"; exit 1; }
CP="$OUT/lib/*"
PKG=io.github.wangnan05563.airmirror

focus() { "$ADB" -s $DEV shell dumpsys window 2>/dev/null | grep -m1 mCurrentFocus | tr -d '\r'; }

code() { # 只读取码：dump -> 本地解析 6 位数字节点，并断言包归属
  for _ in 1 2 3 4 5; do
    "$ADB" -s $DEV shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
    "$ADB" -s $DEV pull /sdcard/ui.xml "$OUT/.dump.xml" >/dev/null 2>&1
    "$ADB" -s $DEV shell rm -f /sdcard/ui.xml
    if [ -s "$OUT/.dump.xml" ]; then
      C=$(PYTHONIOENCODING=utf-8 python - "$OUT/.dump.xml" <<'PY'
import re,sys
t=open(sys.argv[1],encoding='utf-8',errors='replace').read()
m=[x for x in re.findall(r'text="([^"]*)"',t) if re.fullmatch(r'\d{6}',x.strip())]
own = 'package="io.github.wangnan05563.airmirror"' in t
print((m[0].strip() if (m and own) else ""))
PY
)
      rm -f "$OUT/.dump.xml"
      [ -n "$C" ] && { echo "$C"; return 0; }
    fi
    sleep 3
  done
  echo ""
}

wrong_of() {
  PYTHONIOENCODING=utf-8 python -c "
c='$1'
print(str((int(c[0])+1)%10)+c[1:] if len(c)==6 and c.isdigit() else '000000')"
}

start_sender() { # $1=tag $2=host $3=port $4=code $5=code-file(optional)
  local tag=$1 host=$2 port=$3 code_arg=$4 code_file=${5:-}
  local arg
  if [ -n "$code_file" ]; then arg="--code-file $code_file"; else arg="--code $code_arg"; fi
  "$JAVA_BIN" -Dfile.encoding=UTF-8 -cp "$CP" io.github.wangnan05563.airmirror.pc.Main \
    --host "$host" --port "$port" $arg --capture desktop --audio false \
    --width 1280 --height 720 --fps 15 > "$OUT/$tag.log" 2>&1 &
  PID=$!
  echo "$PID" > "$OUT/$tag.pid"
}

killpid() { local p=${1:-}; [ -n "$p" ] || return 0; kill -TERM "$p" 2>/dev/null
  for _ in 1 2 3 4 5 6; do sleep 1; ps -p "$p" >/dev/null 2>&1 || return 0; done
  kill -9 "$p" 2>/dev/null; }

cnt() { # $1=tag $2=子串（Java 输出按 UTF-8 落盘）
  PYTHONIOENCODING=utf-8 python -c "
import re
try: d=open('$OUT/$1.log','rb').read().decode('utf-8',errors='replace')
except Exception: d=''
print(len(re.findall(re.escape('''$2'''),d)))"
}

shed_lines() { "$ADB" -s $DEV logcat -d -v time -s AirMirrorReceiver:I 2>/dev/null; }

elapsed() { echo $(( $(date +%s) - T0 )); }

# ---- D0 铺场：重启一次接收页（只在测试前，清理上一轮限流状态）+ adb forward ----
"$ADB" -s $DEV shell input keyevent 224 >/dev/null 2>&1
"$ADB" -s $DEV shell am force-stop $PKG >/dev/null 2>&1
"$ADB" -s $DEV shell am start -n $PKG/.ui.ReceiverActivity >/dev/null 2>&1
sleep 3
echo "D0 焦点=$(focus)"
"$ADB" -s $DEV forward tcp:41533 tcp:41523 >/dev/null 2>&1 || { echo "D0 forward 失败"; exit 1; }
"$ADB" -s $DEV logcat -c -s AirMirrorReceiver:I 2>/dev/null
T0=$(date +%s)
CODE0=$(code)
echo "D1 起始码=$([ -n "$CODE0" ] && echo ok || echo FAIL) t=$(elapsed)s"
[ -n "$CODE0" ] || { echo "D1 取码失败，终止（焦点=$(focus)）"; exit 2; }

# ---- 阶段1：精确 6 次错码，触发 60s peer/device 静默窗与 60s 码锁，不把 strikes 叠到 240s ----
start_sender wrong 127.0.0.1 41533 "$(wrong_of "$CODE0")"
WPID=$PID
echo "D1 wrong-pid=$WPID 错码腿 t=$(elapsed)s"

# 等错码腿累计到第 5 次拒绝再启动同一进程的 right：第 6 次由 right 自己撞开静默窗，
# 这样它既不是提前授权把账本清掉，也不是整轮都停在窗外。
while [ "$(cnt wrong '投屏码不正确')" -lt 5 ] && [ "$(elapsed)" -lt 40 ]; do sleep 1; done
printf '%s' "$CODE0" > "$OUT/right.code"
start_sender right 127.0.0.1 41533 "" "$OUT/right.code"
RPID=$PID
echo "D2 right-pid=$RPID 起始旧码，轮询 180s t=$(elapsed)s"
sleep 3
killpid $WPID
echo "D1 发送端 重连=$(cnt wrong '秒后重连') 限流提示=$(cnt wrong '疑似被接收端限流')"
shed_lines > "$OUT/receiver-wrong.log"
echo "D1 接收端 breach=$(grep -c 'abuse guard on' "$OUT/receiver-wrong.log") shed=$(grep -c 'silent window' "$OUT/receiver-wrong.log")"
SAME=0; ROTATED=0; PAUSED=0; T=0
while [ $T -lt 180 ]; do
  ps -p $RPID >/dev/null 2>&1 || { echo "D2 进程已退出 t=$T（不应发生）"; break; }
  if [ "$(cnt right '已授权')" -ge 1 ]; then
    SAME=1
    ps -p $RPID >/dev/null 2>&1 || SAME=0
    echo "D2 同实例已授权 t=$(elapsed)s pid-alive=$SAME 换码=$ROTATED"
    break
  fi
  # 静默窗 60s 从第 6 笔错码起算（约 t=91）。先在窗内清空码文件让同一进程暂停重连，
  # 避免窗口结束的旧码撞击再次把 CastCode 锁住；窗过期后读新码写入，进程原地恢复。
  if [ "$PAUSED" = "0" ] && [ "$(elapsed)" -ge 85 ]; then
    : > "$OUT/right.code"; PAUSED=1
    echo "D2 已清空码文件，同一进程暂停重连 t=$(elapsed)s"
  fi
  if [ "$ROTATED" = "0" ] && [ "$(elapsed)" -ge 90 ]; then
    NEWCODE=$(code)
    if [ -n "$NEWCODE" ] && [ "$NEWCODE" != "$CODE0" ]; then
      printf '%s' "$NEWCODE" > "$OUT/right.code"; ROTATED=1
      echo "D2 新码已写入 t=$(elapsed)s（不打印码值）"
    fi
  fi
  sleep 5; T=$((T+5))
done
killpid $RPID
shed_lines > "$OUT/receiver-right.log"
echo "D2 重连=$(cnt right '秒后重连') 限流提示=$(cnt right '疑似被接收端限流') 最大退避=$(PYTHONIOENCODING=utf-8 python -c "
import re
d=open('$OUT/right.log','rb').read().decode('utf-8',errors='replace')
n=[int(x) for x in re.findall(r'(\d+) 秒后重连',d)]
print(max(n) if n else 0, n[:10])")"

# ---- 阶段3：邻居腿——不同来源 127.0.0.2 + 不同 device id，错码应 CODE_DENIED 而不是静默窗 ----
NEIGH=0
if [ "$SAME" = "1" ]; then
  NCODE=$(code); [ -n "$NCODE" ] || NCODE=$CODE0
  NEIGHCODE=$(wrong_of "$NCODE")
  "$ADB" -s $DEV logcat -c -s AirMirrorReceiver:I 2>/dev/null
  "$JAVA_BIN" -Dfile.encoding=UTF-8 -cp "$CP" io.github.wangnan05563.airmirror.pc.Main \
    --host 127.0.0.1 --port 41533 --bind-address 127.0.0.2 --code "$NEIGHCODE" --device-id "t06925-neighbor" \
    --capture desktop --audio false --width 1280 --height 720 --fps 15 > "$OUT/neighbor.log" 2>&1 &
  NPID=$!; echo "$NPID" > "$OUT/neighbor.pid"
  echo "D3 neighbor-pid=$NPID via 127.0.0.2 t=$(elapsed)s"
  sleep 12
  NEIGH=$(cnt neighbor '投屏码被拒')
  echo "D3 neighbor 被拒=$NEIGH 连接中断=$(cnt neighbor '连接中断')"
  shed_lines > "$OUT/receiver-neighbor.log"
  echo "D3 neighbor 静默挡=$(grep -c 'connection shed' "$OUT/receiver-neighbor.log")"
  killpid $NPID
fi

# ---- 收场 ----
"$ADB" -s $DEV forward --remove tcp:41533 >/dev/null 2>&1
rm -f "$OUT/.dump.xml" "$OUT/right.code"
echo "VERDICT breach=$(grep -c 'abuse guard on' "$OUT/receiver-wrong.log" 2>/dev/null) same=$SAME rotated=$ROTATED neighbor_denied=$NEIGH"
echo "D 完成 t=$(elapsed)s"
