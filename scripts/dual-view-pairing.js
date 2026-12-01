#!/usr/bin/env node
// T06869：双口径取证行的「同窗配对」判据。
//
// 旧判据（`.scratch/t06863-check.js`）把每条 av-drift 与「它之前最近一条 latency n=」逐字段比对，
// 实测一致率只有 53%/63%。根因不是统计算错，而是两条日志线各自取快照：
// `latency` 行来自 pollLatency 的 takeLatencyWindow（每 30 帧一张，取走即空），
// `av-drift` 行来自 sampleAvSync 的 peekLatencyWindow（每秒一次，不消耗策略输入）。
// 30 帧窗口在 60fps 下只有半秒 → 两条线经常落在相邻两窗上，「最近一条」根本不是同一批帧。
//
// 本脚本按 T06869 新加的 `win=<窗口序号>` 配对：同 win 才比对，跨 win 单独计数。
// 于是「字段一致率」这句话有了主语——同窗必须逐字段相等，跨窗不等是预期而不是 bug。
//
// 用法: node scripts/dual-view-pairing.js <logcat.txt>
// 只读，不写库、不改被测代码。
'use strict';
const fs = require('fs');

const [ , , logPath ] = process.argv;
if ( !logPath ) {
  console.error('用法: node scripts/dual-view-pairing.js <logcat.txt>');
  process.exit(2);
}
const lines = fs.readFileSync(logPath, 'utf8').replace(/\r/g, '').split('\n');

// 与 scripts/latency-windows.js 同源的两组锚点，这里只取配对需要的字段。
const winRe = /latency n=(\d+) p50=(\d+)ms p90=(\d+)ms max=(\d+)ms.*?延迟\(含扣帧\)p90=(\d+)ms.*?扣帧p50=(\d+)ms 扣帧p90=(\d+)ms 扣帧帧数=(\d+).*?延迟\(含扣帧\)p50=(\d+)ms 延迟\(含扣帧\)p80=(\d+)ms 管线p80=(\d+)ms win=(\d+)/;
const driftRe = /av-drift (-?\d+)ms.*?扣帧时长=p50=(\d+)ms p90=(\d+)ms 扣过 (\d+)\/(\d+) 帧 画面延迟\(管线\/含扣帧\)p90=(\d+)\/(\d+)ms win=(\d+)/;

const wins = new Map();
let winLines = 0;
let winNoSeq = 0;
const drifts = [];
let driftLines = 0;
let driftNoSeq = 0;
for ( const line of lines ) {
  if ( line.includes('latency n=') ) {
    winLines++;
    const m = line.match(winRe);
    if ( !m ) { winNoSeq++; continue; }
    // winRe 捕获组：1 n, 2 p50, 3 p90, 4 max, 5 含扣帧p90, 6 扣帧p50, 7 扣帧p90,
    // 8 扣帧帧数, 9 含扣帧p50, 10 含扣帧p80, 11 管线p80, 12 win。
    // 早先按 m[10] 取键 = 把「含扣帧p80」当成了窗口序号，于是 drift win=155 会去配
    // 碰巧 含扣帧p80=155 的另一个窗（win=136），把正确打点误判成「同窗不一致」。
    wins.set(+m[ 12 ], {
      frames: +m[ 1 ], p50: +m[ 2 ], p90: +m[ 3 ], p90w: +m[ 5 ], holdP50: +m[ 6 ], holdP90: +m[ 7 ],
      holdFrames: +m[ 8 ], p50w: +m[ 9 ], p80w: +m[ 10 ], pipeP80: +m[ 11 ], line,
    });
  }
  if ( line.includes('av-drift') ) {
    driftLines++;
    const m = line.match(driftRe);
    if ( !m ) { driftNoSeq++; continue; }
    drifts.push({
      drift: +m[ 1 ], holdP50: +m[ 2 ], holdP90: +m[ 3 ], holdFrames: +m[ 4 ], frames: +m[ 5 ],
      p90: +m[ 6 ], p90w: +m[ 7 ], win: +m[ 8 ], line,
    });
  }
}

console.log(`文件: ${ logPath }`);
console.log(`判定窗行: ${ winLines } 条（可解析 win 序号: ${ wins.size } 条，无序号/旧格式: ${ winNoSeq } 条）`);
console.log(`av-drift 行: ${ driftLines } 条（带 win 序号: ${ drifts.length } 条，无序号/UNKNOWN: ${ driftNoSeq } 条）`);
if ( !drifts.length ) {
  console.log('没有带 win= 的 av-drift 行：被测包早于 T06869 打点，无法做同窗配对。');
  process.exit(1);
}

let paired = 0;
let sameWinDiff = 0;
let orphan = 0;
const samples = [];
for ( const d of drifts ) {
  const w = wins.get(d.win);
  if ( !w ) { orphan++; continue; }
  paired++;
  const ok = d.p90 === w.p90 && d.p90w === w.p90w && d.holdP50 === w.holdP50 &&
    d.holdP90 === w.holdP90 && d.holdFrames === w.holdFrames && d.frames === w.frames;
  if ( !ok ) {
    sameWinDiff++;
    if ( samples.length < 3 ) samples.push({ d: d.line.trim().slice(0, 240), w: w.line.trim().slice(0, 240) });
  }
}
const span = [ ...wins.keys() ];
const monotonic = drifts.every(( d, i ) => i === 0 || d.win >= drifts[ i - 1 ].win);
console.log('');
console.log('同窗配对（win 序号相等才比对，逐字段）:');
console.log(`  配对成功 ${ paired } 条 / 同窗不一致 ${ sameWinDiff } 条 / 找不到同窗判定窗行 ${ orphan } 条`);
console.log(`  一致率: ${ paired ? ( ( ( paired - sameWinDiff ) * 100 / paired ).toFixed(1) ) : '0.0' }%（旧「最近一条」判据在同批日志上只有 53%/63%）`);
console.log(`  win 序号单调不回退: ${ monotonic ? 'PASS' : 'FAIL' }（范围 ${ Math.min(...span) }~${ Math.max(...span) }）`);
console.log(`  跨窗 orphan 说明: av-drift 每秒一条、判定窗每 30 帧一条，orphan 应为「该窗被 pollLatency 取走后未再打」的少量样本`);
for ( const s of samples ) console.log(`  同窗不一致样例:\n    drift: ${s.d}\n    win  : ${s.w}`);
const verdict = paired > 0 && sameWinDiff === 0 && monotonic;
console.log('');
console.log(`判定: ${ verdict ? 'PASS —— 两条取证行按 win 序号配对后逐字段自洽' : 'NOT_PASS —— 见上面计数'}`);
