#!/usr/bin/env node
// T06869 根因归因：证明旧「跨行恒等式」53% 的不一致来自配对键错位，而不是统计算错。
//
// 做法：对修复前的现场日志，逐条 av-drift 分别与「它之前最近一条判定窗行」和
// 「它之后第一条判定窗行」做逐字段比对。若不一致项绝大多数等于「之后那条」，
// 就说明 av-drift 打印时读到的是当时尚未落日志的那一份窗口快照 —— 同一对象、不同打印时刻，
// 按日志位置配对必然错配。这正是补 `win=<窗口序号>` 配对的依据。
//
// 用法: node scripts/dual-view-attribution.js <修复前 logcat.txt>
'use strict';
const fs = require('fs');
const [ , , logPath ] = process.argv;
if ( !logPath ) { console.error('用法: node scripts/dual-view-attribution.js <logcat.txt>'); process.exit(2); }
const lines = fs.readFileSync(logPath, 'utf8').replace(/\r/g, '').split('\n');
const WIN = /latency n=(\d+) p50=(\d+)ms p90=(\d+)ms max=(\d+)ms.*?延迟\(含扣帧\)p90=(\d+)ms.*?扣帧p50=(\d+)ms 扣帧p90=(\d+)ms 扣帧帧数=(\d+)/;
const DRIFT = /av-drift (-?\d+)ms.*?扣帧时长=p50=(\d+)ms p90=(\d+)ms 扣过 (\d+)\/(\d+) 帧 画面延迟\(管线\/含扣帧\)p90=(\d+)\/(\d+)ms/;
const wins = [];
const drifts = [];
lines.forEach(( line, i ) => {
  const m = line.match(WIN);
  if ( m ) wins.push({ i, n: +m[ 1 ], p90: +m[ 3 ], p90w: +m[ 5 ], h50: +m[ 6 ], h90: +m[ 7 ], hf: +m[ 8 ] });
  const d = line.match(DRIFT);
  if ( d ) drifts.push({ i, n: +d[ 5 ], p90: +d[ 6 ], p90w: +d[ 7 ], h50: +d[ 2 ], h90: +d[ 3 ], hf: +d[ 4 ] });
} );
const same = ( a, b ) => a.p90 === b.p90 && a.p90w === b.p90w && a.h50 === b.h50 && a.h90 === b.h90 && a.hf === b.hf && a.n === b.n;
let prev = 0;
let next = 0;
let neither = 0;
let none = 0;
for ( const d of drifts ) {
  let pv = null;
  let nx = null;
  for ( const w of wins ) {
    if ( w.i < d.i ) pv = w; else if ( !nx ) nx = w;
  }
  if ( pv && same( d, pv ) ) prev++;
  else if ( nx && same( d, nx ) ) next++;
  else if ( !pv && !nx ) none++;
  else neither++;
}
console.log(`文件: ${ logPath }`);
console.log(`判定窗行: ${ wins.length } 条  av-drift 行: ${ drifts.length } 条`);
console.log(`  等于「之前最近」窗口行: ${ prev }`);
console.log(`  等于「之后第一条」窗口行: ${ next }（av-drift 读的是当时尚未打印的那一窗）`);
console.log(`  两者都不等: ${ neither }   无可比对行: ${ none }`);
console.log(`  旧判据错配中可由「同 win 序号配对」解释的比例: ${ next }/${ next + neither }`);
