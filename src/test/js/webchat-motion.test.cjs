'use strict';
const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const path = require('node:path');
const source = fs.readFileSync(path.join(__dirname, '../../main/resources/assets/aisyscompanion/webchat/chat.js'), 'utf8');
const seam = source.split('// BEGIN scroll motion')[1].split('\n').slice(1).join('\n').split('// END scroll motion')[0];
const create = vm.runInNewContext(seam + '\ncreateScrollMotion;');
function fixture() {
  let time = 0, id = 0, reduced = false;
  const frames = new Map(), completed = [];
  const element = { scrollTop: 0, scrollHeight: 1000, clientHeight: 200 };
  const motion = create({ requestFrame: f => { frames.set(++id, f); return id; }, cancelFrame: n => frames.delete(n), now: () => time, reduced: () => reduced, settled: k => completed.push(k) });
  return { motion, element, frames, completed, reduce: () => reduced = true,
    tick(t) { time = t; const callbacks = [...frames.values()]; frames.clear(); callbacks.forEach(f => f(t)); } };
}
test('coarse movement eases over 160ms and settles without a live frame', () => {
  const f = fixture(); f.motion.to(f.element, 400, 'wheel');
  assert.equal(f.element.scrollTop, 0); f.tick(80); assert.equal(f.element.scrollTop, 350);
  f.tick(160); assert.equal(f.element.scrollTop, 400); assert.equal(f.frames.size, 0); assert.deepEqual(f.completed, ['wheel']);
});
test('repeated identical follow target does not restart interpolation', () => {
  const f = fixture(); f.motion.to(f.element, 400); f.tick(80); f.motion.to(f.element, 400); f.tick(160);
  assert.equal(f.element.scrollTop, 400); assert.equal(f.frames.size, 0);
});
test('wheel accumulation uses pending target and reversal starts at visible position', () => {
  const f = fixture(); f.motion.to(f.element, 100, 'wheel'); f.tick(40);
  f.motion.to(f.element, f.motion.target(f.element) + 100, 'wheel'); assert.equal(f.motion.target(f.element), 200);
  const visible = f.element.scrollTop; f.motion.to(f.element, 0, 'wheel'); assert.equal(f.element.scrollTop, visible);
  f.tick(200); assert.equal(f.element.scrollTop, 0); assert.equal(f.frames.size, 0);
});
test('targets clamp to the actual scroll range, including undersized content', () => {
  const f = fixture(); f.motion.to(f.element, 9999, 'anchor', true); assert.equal(f.element.scrollTop, 800);
  f.motion.to(f.element, -2, 'anchor', true); assert.equal(f.element.scrollTop, 0);
  f.element.scrollHeight = 50; f.motion.to(f.element, 9999, 'anchor', true); assert.equal(f.element.scrollTop, 0);
});
test('history correction cancels motion and places the keyed anchor immediately', () => {
  const f = fixture(); f.motion.to(f.element, 800); f.tick(40); f.motion.to(f.element, 180, 'anchor', true);
  assert.equal(f.element.scrollTop, 180); assert.equal(f.frames.size, 0); f.tick(500); assert.equal(f.element.scrollTop, 180);
});
test('manual takeover cancels all queued work without changing the visible offset', () => {
  const f = fixture(); f.motion.to(f.element, 800); f.tick(40); const top = f.element.scrollTop; f.motion.cancel(); f.tick(500);
  assert.equal(f.element.scrollTop, top); assert.equal(f.frames.size, 0); assert.equal(f.motion.active(f.element), false);
});
test('reduced motion places immediately and never schedules animation', () => {
  const f = fixture(); f.reduce(); f.motion.to(f.element, 400, 'wheel'); assert.equal(f.element.scrollTop, 400); assert.equal(f.frames.size, 0);
});
test('switching nested scroll elements cancels the old animation', () => {
  const f = fixture(), nested = { scrollTop: 10, scrollHeight: 300, clientHeight: 100 };
  f.motion.to(f.element, 400); f.motion.to(nested, 100, 'wheel'); f.tick(160);
  assert.equal(f.element.scrollTop, 0); assert.equal(nested.scrollTop, 100); assert.equal(f.frames.size, 0);
});
