#!/usr/bin/env node
// T06823：接收端延迟窗口的唯一解析入口。
//
// 背景：同一批 logcat 曾用两份脚本（`.scratch/t06121-m3-analyze.js` 与
// `.scratch/t06125-soak-window.js`）算出不同的 p90（中位差 8ms、最大值差 360ms），
// 根因是其中一份把「每 30 帧进度行」里内嵌的分位数也当成窗口样本重复计入。
// 本脚本只认 `pollLatency` 打出的独立 `latency n=` 行，并按 T06823 的双口径分别汇总，
// 从此 T06121 / T06125 / T06128 引用的延迟数字都以这份输出为准。
//
// 用法: node scripts/latency-windows.js <logcat.txt> [目标p90毫秒=150]
// 只读，不写库、不改被测代码。
'use strict';
const fs = require('fs');

const [ , , logPath, targetArg ] = process.argv;
if ( !logPath ) {
  console.error('用法: node scripts/latency-windows.js <logcat.txt> [目标p90毫秒=150]');
  process.exit(2);
}
const TARGET = Number(targetArg || 150);

// 管线口径键名与顺序是历史锚点（n= p50= p90= max=），含扣帧口径只追加在其后。
const windowRe = /latency n=(\d+) p50=(\d+)ms p90=(\d+)ms max=(\d+)ms(?:.*?延迟\(含扣帧\)p90=(\d+)ms)?(?:.*?扣帧p50=(\d+)ms)?(?:.*?扣帧p90=(\d+)ms 扣帧帧数=(\d+))?/;

const rows = [];
let legacy = 0;
for ( const line of fs.readFileSync(logPath, 'utf8').split(/\r?\n/) ) {
  const m = line.match(windowRe);
  if ( !m ) continue;
  if ( m[ 5 ] === undefined ) legacy++;
  rows.push({
    frames: +m[ 1 ],
    p50: +m[ 2 ],
    p90: +m[ 3 ],
    max: +m[ 4 ],
    p90WithHold: m[ 5 ] === undefined ? null : +m[ 5 ],
    holdP50: m[ 6 ] === undefined ? null : +m[ 6 ],
    holdP90: m[ 7 ] === undefined ? null : +m[ 7 ],
    holdFrames: m[ 8 ] === undefined ? null : +m[ 8 ],
  });
}

const q = ( list, p ) => {
  if ( !list.length ) return null;
  const sorted = [ ...list ].sort(( a, b ) => a - b);
  const idx = Math.min(sorted.length - 1, Math.ceil(( sorted.length * p ) / 100) - 1);
  return sorted[ Math.max(0, idx) ];
};
const describe = ( name, list ) => {
  if ( !list.length ) {
    console.log(`${ name }: 无样本`);
    return;
  }
  const over = list.filter(( v ) => v > TARGET ).length;
  console.log(
    `${ name }: 窗口=${ list.length } min=${ Math.min(...list) }ms ` +
    `中位=${ q(list, 50) }ms p90=${ q(list, 90) }ms max=${ Math.max(...list) }ms ` +
    `超${ TARGET }ms=${ over }窗(${ (( over * 100) / list.length ).toFixed(1) }%)`,
  );
};

const pipeline = rows.map(( r ) => r.p90 );
const withHold = rows.map(( r ) => r.p90WithHold ).filter(( v ) => v !== null );
const holdOnly = rows.map(( r ) => r.holdP90 ).filter(( v ) => v !== null );

console.log(`文件: ${ logPath }`);
console.log(`独立 latency 窗口行: ${ rows.length } 条（其中旧口径日志、无含扣帧字段: ${ legacy } 条）`);
if ( !rows.length ) {
  console.log('没有解析到任何 `latency n=` 行：确认日志来自 AirMirrorReceiver 且未被截断。');
  process.exit(1);
}
describe('延迟(管线/阶梯判决口径)', pipeline);
describe('延迟(含扣帧/用户可见口径)', withHold);
describe('扣帧等待时长本身', holdOnly);

const heldRatio = rows.filter(( r ) => r.holdFrames !== null && r.frames > 0 );
if ( heldRatio.length ) {
  const ratios = heldRatio.map(( r ) => ( r.holdFrames * 100) / r.frames );
  console.log(`被扣帧占渲染帧: 中位=${ q(ratios, 50) }% 最大=${ Math.max(...ratios) }%`);
}
if ( !withHold.length ) {
  console.log(`⚠ 这批日志没有含扣帧字段（早于 T06823 的打点），只能声明管线口径；对外说「延迟达标」时必须注明口径。`);
} else {
  console.log(`口径声明: 画质阶梯判的是管线 p90；AC-02/AC-09 对外引用的必须是含扣帧 p90，两者不得互相替代。`);
}
