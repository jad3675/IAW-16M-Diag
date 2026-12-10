// A small 68HC11 emulator: the instructions the 1.6M's program uses, and the flags they set.
// It exists so the page can run the ECU's own sums on a chip image the visitor has opened, and
// show what that chip's code computes instead of what a model of its tables would predict.
// No peripherals here: ecu.js supplies those. Works in a browser and under Node.
(function (root) {
  'use strict';

  const INH = { 0x00: 'test', 0x01: 'nop', 0x02: 'idiv', 0x03: 'fdiv', 0x04: 'lsrd', 0x05: 'asld', 0x06: 'tap', 0x07: 'tpa', 0x08: 'inx', 0x09: 'dex',
    0x0A: 'clv', 0x0B: 'sev', 0x0C: 'clc', 0x0D: 'sec', 0x0E: 'cli', 0x0F: 'sei', 0x10: 'sba', 0x11: 'cba', 0x16: 'tab', 0x17: 'tba', 0x19: 'daa',
    0x1B: 'aba', 0x30: 'tsx', 0x31: 'ins', 0x32: 'pula', 0x33: 'pulb', 0x34: 'des', 0x35: 'txs', 0x36: 'psha', 0x37: 'pshb', 0x38: 'pulx',
    0x39: 'rts', 0x3A: 'abx', 0x3B: 'rti', 0x3C: 'pshx', 0x3D: 'mul', 0x3E: 'wai', 0x3F: 'swi', 0x40: 'nega', 0x43: 'coma', 0x44: 'lsra',
    0x46: 'rora', 0x47: 'asra', 0x48: 'asla', 0x49: 'rola', 0x4A: 'deca', 0x4C: 'inca', 0x4D: 'tsta', 0x4F: 'clra', 0x50: 'negb', 0x53: 'comb',
    0x54: 'lsrb', 0x56: 'rorb', 0x57: 'asrb', 0x58: 'aslb', 0x59: 'rolb', 0x5A: 'decb', 0x5C: 'incb', 0x5D: 'tstb', 0x5F: 'clrb', 0x8F: 'xgdx', 0xCF: 'stop' };
  const REL = { 0x20: 'bra', 0x21: 'brn', 0x22: 'bhi', 0x23: 'bls', 0x24: 'bcc', 0x25: 'bcs', 0x26: 'bne', 0x27: 'beq', 0x28: 'bvc', 0x29: 'bvs',
    0x2A: 'bpl', 0x2B: 'bmi', 0x2C: 'bge', 0x2D: 'blt', 0x2E: 'bgt', 0x2F: 'ble', 0x8D: 'bsr' };
  const MEM = { 0x0: 'neg', 0x3: 'com', 0x4: 'lsr', 0x6: 'ror', 0x7: 'asr', 0x8: 'asl', 0x9: 'rol', 0xA: 'dec', 0xC: 'inc', 0xD: 'tst', 0xE: 'jmp', 0xF: 'clr' };
  const ACCA = ['suba', 'cmpa', 'sbca', 'subd', 'anda', 'bita', 'ldaa', 'staa', 'eora', 'adca', 'oraa', 'adda', 'cpx', 'jsr', 'lds', 'sts'];
  const ACCB = ['subb', 'cmpb', 'sbcb', 'addd', 'andb', 'bitb', 'ldab', 'stab', 'eorb', 'adcb', 'orab', 'addb', 'ldd', 'std', 'ldx', 'stx'];
  const Y_FORM = { inx: 'iny', dex: 'dey', tsx: 'tsy', txs: 'tys', pulx: 'puly', abx: 'aby', pshx: 'pshy', xgdx: 'xgdy', cpx: 'cpy', ldx: 'ldy', stx: 'sty' };
  const CPD_FORM = { subd: 'cpd', cpx: 'cpy', ldx: 'ldy', stx: 'sty' };
  const WIDE = { subd: 1, cpx: 1, lds: 1, addd: 1, ldd: 1, ldx: 1 };
  const NO_IMM = { staa: 1, stab: 1, jsr: 1, sts: 1, std: 1, stx: 1 };

  const IMM = 0, DIR = 1, EXT = 2, INDX = 3, INDY = 4, INHM = 5, RELM = 6;

  /** Decode one instruction from m (a 64K array) at pc. Null if it is not an instruction. */
  function decode(m, pc) {
    let p = pc, op = m[p & 0xFFFF], pre = 0;
    if (op === 0x18 || op === 0x1A || op === 0xCD) { pre = op; p++; op = m[p & 0xFFFF]; }
    const n = p - pc + 1;
    const g = (a) => m[a & 0xFFFF];
    const rel = (at, next) => { const r = g(at); return (next + (r > 127 ? r - 256 : r)) & 0xFFFF; };
    const ind = (pre === 0x18 || pre === 0xCD) ? INDY : INDX;
    const fix = (mn) => pre === 0x18 ? (Y_FORM[mn] || mn) : pre === 0x1A ? (CPD_FORM[mn] || mn) : pre === 0xCD ? (mn === 'subd' ? 'cpd' : mn) : mn;
    const I = (len, mn, mode, opnd, mask, target) => ({ n: len, mn, mode, op: opnd === undefined ? 0 : opnd, mask: mask === undefined ? 0 : mask, target: target === undefined ? -1 : target, f: null });

    if (INH[op] !== undefined) {
      if (pre && [0x08, 0x09, 0x30, 0x35, 0x38, 0x3A, 0x3C, 0x8F].indexOf(op) < 0) return null;
      if (pre && pre !== 0x18) return null;
      return I(n, fix(INH[op]), INHM);
    }
    if (REL[op] !== undefined) {
      if (pre) return null;
      return I(n + 1, REL[op], RELM, rel(p + 1, p + 2));
    }
    if (op >= 0x12 && op <= 0x15) {
      if (pre) return null;
      const mn = ['brset', 'brclr', 'bset', 'bclr'][op - 0x12];
      if (op < 0x14) return I(n + 3, mn, DIR, g(p + 1), g(p + 2), rel(p + 3, p + 4));
      return I(n + 2, mn, DIR, g(p + 1), g(p + 2));
    }
    if (op >= 0x1C && op <= 0x1F) {
      if (pre !== 0 && pre !== 0x18) return null;
      const mn = ['bset', 'bclr', 'brset', 'brclr'][op - 0x1C];
      if (op >= 0x1E) return I(n + 3, mn, ind, g(p + 1), g(p + 2), rel(p + 3, p + 4));
      return I(n + 2, mn, ind, g(p + 1), g(p + 2));
    }
    const hi = op >> 4, lo = op & 15;
    if (hi === 6 && MEM[lo] !== undefined) {
      if (pre !== 0 && pre !== 0x18) return null;
      return I(n + 1, MEM[lo], ind, g(p + 1));
    }
    if (hi === 7 && MEM[lo] !== undefined) {
      if (pre) return null;
      return I(n + 2, MEM[lo], EXT, (g(p + 1) << 8) | g(p + 2));
    }
    if (hi >= 8) {
      const mn = (hi < 0xC ? ACCA : ACCB)[lo], mode = (hi - 8) % 4;      // 0 imm, 1 dir, 2 indexed, 3 ext
      if (mode === 0) {
        if (NO_IMM[mn]) return null;
        if (pre === 0x18 && op !== 0x8C && op !== 0xCE) return null;
        if (pre === 0x1A && op !== 0x83) return null;
        if (pre === 0xCD) return null;
        return WIDE[mn] ? I(n + 2, fix(mn), IMM, (g(p + 1) << 8) | g(p + 2)) : I(n + 1, fix(mn), IMM, g(p + 1));
      }
      if (mode === 1) {
        if (pre === 0x18 && op !== 0x9C && op !== 0xDE && op !== 0xDF) return null;
        if (pre === 0x1A && op !== 0x93) return null;
        if (pre === 0xCD) return null;
        return I(n + 1, fix(mn), DIR, g(p + 1));
      }
      if (mode === 3) {
        if (pre === 0x18 && op !== 0xBC && op !== 0xFE && op !== 0xFF) return null;
        if (pre === 0x1A && op !== 0xB3) return null;
        if (pre === 0xCD) return null;
        return I(n + 2, fix(mn), EXT, (g(p + 1) << 8) | g(p + 2));
      }
      const special = op === 0xA3 || op === 0xAC || op === 0xEE || op === 0xEF;
      if ((pre === 0x1A || pre === 0xCD) && !special) return null;
      let mn2 = mn;
      if (pre === 0x18) mn2 = (op === 0xAC || op === 0xEE || op === 0xEF) ? (({ cpx: 'cpy', ldx: 'ldy', stx: 'sty' })[mn] || mn) : mn;
      else if (pre === 0x1A) mn2 = CPD_FORM[mn];
      else if (pre === 0xCD) mn2 = mn === 'subd' ? 'cpd' : mn;
      return I(n + 1, mn2, pre === 0x1A ? INDX : ind, g(p + 1));
    }
    return null;
  }

  class Halt extends Error {}

  class CPU {
    /** image: the chip, 32K or 64K. It is mapped at 8000 to FFFF; everything below starts at zero. */
    constructor(image) {
      this.mem = new Uint8Array(0x10000);
      this.mem.set(image.subarray ? image.subarray(image.length - 0x8000) : image.slice(-0x8000), 0x8000);
      this.a = 0; this.b = 0; this.x = 0; this.y = 0; this.sp = 0x03C0; this.pc = 0;
      this.c = 0; this.v = 0; this.z = 0; this.n = 0; this.i = 1;
      this.steps = 0;
      this.cache = new Array(0x8000);        // decoded instructions, for addresses in the chip only
    }
    r8(a) { return this.mem[a & 0xFFFF]; }
    r16(a) { return (this.r8(a) << 8) | this.r8(a + 1); }
    w8(a, v) {
      a &= 0xFFFF;
      if (a >= 0x8000) throw new Halt('write to ROM at ' + a.toString(16) + ' from ' + this.pc.toString(16));
      this.mem[a] = v & 0xFF;
    }
    w16(a, v) { this.w8(a, v >> 8); this.w8(a + 1, v); }
    get d() { return (this.a << 8) | this.b; }
    set d(v) { this.a = (v >> 8) & 0xFF; this.b = v & 0xFF; }
    push8(v) { this.w8(this.sp, v); this.sp = (this.sp - 1) & 0xFFFF; }
    pull8() { this.sp = (this.sp + 1) & 0xFFFF; return this.r8(this.sp); }
    push16(v) { this.push8(v); this.push8(v >> 8); }
    pull16() { const h = this.pull8(); return (h << 8) | this.pull8(); }

    nz8(v) { this.n = (v >> 7) & 1; this.z = (v & 0xFF) === 0 ? 1 : 0; }
    nz16(v) { this.n = (v >> 15) & 1; this.z = (v & 0xFFFF) === 0 ? 1 : 0; }
    add8(x, y, c) { let r = x + y + c; this.c = r > 0xFF ? 1 : 0; this.v = ((x ^ r) & (y ^ r) & 0x80) ? 1 : 0; r &= 0xFF; this.nz8(r); return r; }
    sub8(x, y, c) { let r = x - y - c; this.c = r < 0 ? 1 : 0; this.v = ((x ^ y) & (x ^ r) & 0x80) ? 1 : 0; r &= 0xFF; this.nz8(r); return r; }
    add16(x, y) { let r = x + y; this.c = r > 0xFFFF ? 1 : 0; this.v = ((x ^ r) & (y ^ r) & 0x8000) ? 1 : 0; r &= 0xFFFF; this.nz16(r); return r; }
    sub16(x, y) { let r = x - y; this.c = r < 0 ? 1 : 0; this.v = ((x ^ y) & (x ^ r) & 0x8000) ? 1 : 0; r &= 0xFFFF; this.nz16(r); return r; }

    ea(ins) {
      switch (ins.mode) {
        case DIR: case EXT: return ins.op;
        case INDX: return (this.x + ins.op) & 0xFFFF;
        case INDY: return (this.y + ins.op) & 0xFFFF;
        default: return -1;
      }
    }
    val8(ins) { return ins.mode === IMM ? ins.op : this.r8(this.ea(ins)); }
    val16(ins) { return ins.mode === IMM ? ins.op : this.r16(this.ea(ins)); }

    rmw(kind, v) {
      let r, c;
      switch (kind) {
        case 'neg': r = (-v) & 0xFF; this.c = r !== 0 ? 1 : 0; this.v = r === 0x80 ? 1 : 0; this.nz8(r); return r;
        case 'com': r = (~v) & 0xFF; this.c = 1; this.v = 0; this.nz8(r); return r;
        case 'lsr': this.c = v & 1; r = v >> 1; this.nz8(r); this.v = this.n ^ this.c; return r;
        case 'ror': c = v & 1; r = (v >> 1) | (this.c << 7); this.c = c; this.nz8(r); this.v = this.n ^ this.c; return r;
        case 'asr': this.c = v & 1; r = (v >> 1) | (v & 0x80); this.nz8(r); this.v = this.n ^ this.c; return r;
        case 'asl': this.c = (v >> 7) & 1; r = (v << 1) & 0xFF; this.nz8(r); this.v = this.n ^ this.c; return r;
        case 'rol': c = (v >> 7) & 1; r = ((v << 1) | this.c) & 0xFF; this.c = c; this.nz8(r); this.v = this.n ^ this.c; return r;
        case 'dec': r = (v - 1) & 0xFF; this.v = v === 0x80 ? 1 : 0; this.nz8(r); return r;
        case 'inc': r = (v + 1) & 0xFF; this.v = v === 0x7F ? 1 : 0; this.nz8(r); return r;
        case 'tst': this.nz8(v); this.v = 0; this.c = 0; return v;
        case 'clr': this.n = 0; this.z = 1; this.v = 0; this.c = 0; return 0;
      }
      throw new Halt('rmw ' + kind);
    }

    step() {
      const pc = this.pc;
      let ins = pc >= 0x8000 ? this.cache[pc - 0x8000] : undefined;
      if (ins === undefined) {
        ins = decode(this.mem, pc);
        if (ins === null) throw new Halt('undecodable at ' + pc.toString(16) + ': ' + this.mem[pc].toString(16));
        ins.f = HANDLERS[ins.mn];
        if (ins.f === undefined) throw new Halt('unhandled ' + ins.mn + ' at ' + pc.toString(16));
        if (pc >= 0x8000 && pc + ins.n <= 0x10000) this.cache[pc - 0x8000] = ins;
      }
      this.pc = (pc + ins.n) & 0xFFFF;
      this.steps++;
      ins.f(this, ins);
    }

    /** Run a subroutine to its return. */
    call(addr, maxSteps) {
      this.sp = 0x03C0; this.push16(0x7FF0); this.pc = addr;
      let n = 0;
      while (this.pc !== 0x7FF0) { this.step(); if (++n > (maxSteps || 200000)) throw new Halt('ran too long, pc ' + this.pc.toString(16)); }
      return n;
    }
    /** Run from addr until the program counter reaches stop. */
    run(addr, stop, maxSteps) {
      this.pc = addr;
      let n = 0;
      while (this.pc !== stop) { this.step(); if (++n > (maxSteps || 200000)) throw new Halt('ran too long, pc ' + this.pc.toString(16)); }
      return n;
    }
  }

  // ---- what each instruction does ----

  const H = {};
  const branch = (test) => (s, i) => { if (test(s)) s.pc = i.op; };
  H.bra = (s, i) => { s.pc = i.op; };
  H.brn = () => {};
  H.bhi = branch((s) => !(s.c || s.z)); H.bls = branch((s) => s.c || s.z);
  H.bcc = branch((s) => !s.c); H.bcs = branch((s) => s.c);
  H.bne = branch((s) => !s.z); H.beq = branch((s) => s.z);
  H.bvc = branch((s) => !s.v); H.bvs = branch((s) => s.v);
  H.bpl = branch((s) => !s.n); H.bmi = branch((s) => s.n);
  H.bge = branch((s) => !(s.n ^ s.v)); H.blt = branch((s) => s.n ^ s.v);
  H.bgt = branch((s) => !(s.z || (s.n ^ s.v))); H.ble = branch((s) => s.z || (s.n ^ s.v));
  H.bsr = (s, i) => { s.push16(s.pc); s.pc = i.op; };

  H.bset = (s, i) => { const ea = s.ea(i), r = s.r8(ea) | i.mask; s.w8(ea, r); s.nz8(r); s.v = 0; };
  H.bclr = (s, i) => { const ea = s.ea(i), r = s.r8(ea) & ~i.mask & 0xFF; s.w8(ea, r); s.nz8(r); s.v = 0; };
  H.brset = (s, i) => { if (((~s.r8(s.ea(i))) & i.mask) === 0) s.pc = i.target; };
  H.brclr = (s, i) => { if ((s.r8(s.ea(i)) & i.mask) === 0) s.pc = i.target; };

  H.nop = () => {}; H.test = () => {};
  H.rts = (s) => { s.pc = s.pull16(); };
  H.rti = (s) => {
    const ccr = s.pull8(); s.b = s.pull8(); s.a = s.pull8(); s.x = s.pull16(); s.y = s.pull16(); s.pc = s.pull16();
    s.c = ccr & 1; s.v = (ccr >> 1) & 1; s.z = (ccr >> 2) & 1; s.n = (ccr >> 3) & 1; s.i = (ccr >> 4) & 1;
  };
  H.mul = (s) => { s.d = s.a * s.b; s.c = (s.b >> 7) & 1; };
  H.idiv = (s) => {
    if (s.x === 0) { s.x = 0xFFFF; s.c = 1; return; }
    const d = s.d, q = Math.floor(d / s.x), r = d % s.x; s.x = q; s.d = r; s.z = q === 0 ? 1 : 0; s.c = 0; s.v = 0;
  };
  H.fdiv = (s) => {
    const d = s.d;
    if (s.x === 0 || d >= s.x) { s.v = (s.x !== 0 && d >= s.x) ? 1 : 0; s.c = s.x === 0 ? 1 : 0; s.x = 0xFFFF; return; }
    const num = d * 65536, q = Math.floor(num / s.x), r = num - q * s.x;
    s.x = q & 0xFFFF; s.d = r & 0xFFFF; s.z = s.x === 0 ? 1 : 0; s.c = 0; s.v = 0;
  };
  H.lsrd = (s) => { let v = s.d; s.c = v & 1; v >>= 1; s.d = v; s.n = 0; s.z = v === 0 ? 1 : 0; s.v = s.c; };
  H.asld = (s) => { let v = s.d; s.c = (v >> 15) & 1; v = (v << 1) & 0xFFFF; s.d = v; s.nz16(v); s.v = s.n ^ s.c; };
  H.xgdx = (s) => { const v = s.x; s.x = s.d; s.d = v; };
  H.xgdy = (s) => { const v = s.y; s.y = s.d; s.d = v; };
  H.abx = (s) => { s.x = (s.x + s.b) & 0xFFFF; };
  H.aby = (s) => { s.y = (s.y + s.b) & 0xFFFF; };
  H.aba = (s) => { s.a = s.add8(s.a, s.b, 0); };
  H.sba = (s) => { s.a = s.sub8(s.a, s.b, 0); };
  H.cba = (s) => { s.sub8(s.a, s.b, 0); };
  H.tab = (s) => { s.b = s.a; s.nz8(s.b); s.v = 0; };
  H.tba = (s) => { s.a = s.b; s.nz8(s.a); s.v = 0; };
  H.tap = (s) => { s.c = s.a & 1; s.v = (s.a >> 1) & 1; s.z = (s.a >> 2) & 1; s.n = (s.a >> 3) & 1; s.i = (s.a >> 4) & 1; };
  H.tpa = (s) => { s.a = 0xC0 | s.c | (s.v << 1) | (s.z << 2) | (s.n << 3) | (s.i << 4); };
  H.inx = (s) => { s.x = (s.x + 1) & 0xFFFF; s.z = s.x === 0 ? 1 : 0; };
  H.dex = (s) => { s.x = (s.x - 1) & 0xFFFF; s.z = s.x === 0 ? 1 : 0; };
  H.iny = (s) => { s.y = (s.y + 1) & 0xFFFF; s.z = s.y === 0 ? 1 : 0; };
  H.dey = (s) => { s.y = (s.y - 1) & 0xFFFF; s.z = s.y === 0 ? 1 : 0; };
  H.ins = (s) => { s.sp = (s.sp + 1) & 0xFFFF; };
  H.des = (s) => { s.sp = (s.sp - 1) & 0xFFFF; };
  H.clc = (s) => { s.c = 0; }; H.sec = (s) => { s.c = 1; };
  H.clv = (s) => { s.v = 0; }; H.sev = (s) => { s.v = 1; };
  H.cli = (s) => { s.i = 0; }; H.sei = (s) => { s.i = 1; };
  H.psha = (s) => { s.push8(s.a); }; H.pshb = (s) => { s.push8(s.b); };
  H.pula = (s) => { s.a = s.pull8(); }; H.pulb = (s) => { s.b = s.pull8(); };
  H.pshx = (s) => { s.push16(s.x); }; H.pshy = (s) => { s.push16(s.y); };
  H.pulx = (s) => { s.x = s.pull16(); }; H.puly = (s) => { s.y = s.pull16(); };
  H.tsx = (s) => { s.x = (s.sp + 1) & 0xFFFF; }; H.tsy = (s) => { s.y = (s.sp + 1) & 0xFFFF; };
  H.txs = (s) => { s.sp = (s.x - 1) & 0xFFFF; }; H.tys = (s) => { s.sp = (s.y - 1) & 0xFFFF; };

  for (const kind of ['neg', 'com', 'lsr', 'ror', 'asr', 'asl', 'rol', 'dec', 'inc', 'tst', 'clr']) {
    H[kind + 'a'] = (s) => { const r = s.rmw(kind, s.a); if (kind !== 'tst') s.a = r; };
    H[kind + 'b'] = (s) => { const r = s.rmw(kind, s.b); if (kind !== 'tst') s.b = r; };
    H[kind] = (s, i) => { const ea = s.ea(i), r = s.rmw(kind, s.r8(ea)); if (kind !== 'tst') s.w8(ea, r); };
  }
  H.jmp = (s, i) => { s.pc = s.ea(i); };
  H.jsr = (s, i) => { const ea = s.ea(i); s.push16(s.pc); s.pc = ea; };

  for (const acc of ['a', 'b']) {
    const get = acc === 'a' ? (s) => s.a : (s) => s.b;
    const set = acc === 'a' ? (s, r) => { s.a = r; } : (s, r) => { s.b = r; };
    H['sta' + acc] = (s, i) => { const cur = get(s); s.w8(s.ea(i), cur); s.nz8(cur); s.v = 0; };
    H['lda' + acc] = (s, i) => { const r = s.val8(i); s.nz8(r); s.v = 0; set(s, r); };
    H['add' + acc] = (s, i) => { set(s, s.add8(get(s), s.val8(i), 0)); };
    H['adc' + acc] = (s, i) => { set(s, s.add8(get(s), s.val8(i), s.c)); };
    H['sub' + acc] = (s, i) => { set(s, s.sub8(get(s), s.val8(i), 0)); };
    H['sbc' + acc] = (s, i) => { set(s, s.sub8(get(s), s.val8(i), s.c)); };
    H['cmp' + acc] = (s, i) => { s.sub8(get(s), s.val8(i), 0); };
    H['and' + acc] = (s, i) => { const r = get(s) & s.val8(i); s.nz8(r); s.v = 0; set(s, r); };
    H['bit' + acc] = (s, i) => { s.nz8(get(s) & s.val8(i)); s.v = 0; };
    H['eor' + acc] = (s, i) => { const r = get(s) ^ s.val8(i); s.nz8(r); s.v = 0; set(s, r); };
    H['ora' + acc] = (s, i) => { const r = get(s) | s.val8(i); s.nz8(r); s.v = 0; set(s, r); };
  }
  H.ldd = (s, i) => { s.d = s.val16(i); s.nz16(s.d); s.v = 0; };
  H.ldx = (s, i) => { s.x = s.val16(i); s.nz16(s.x); s.v = 0; };
  H.ldy = (s, i) => { s.y = s.val16(i); s.nz16(s.y); s.v = 0; };
  H.lds = (s, i) => { s.sp = s.val16(i); };
  H.std = (s, i) => { s.w16(s.ea(i), s.d); s.nz16(s.d); s.v = 0; };
  H.stx = (s, i) => { s.w16(s.ea(i), s.x); s.nz16(s.x); s.v = 0; };
  H.sty = (s, i) => { s.w16(s.ea(i), s.y); s.nz16(s.y); s.v = 0; };
  H.sts = (s, i) => { s.w16(s.ea(i), s.sp); };
  H.addd = (s, i) => { s.d = s.add16(s.d, s.val16(i)); };
  H.subd = (s, i) => { s.d = s.sub16(s.d, s.val16(i)); };
  H.cpd = (s, i) => { s.sub16(s.d, s.val16(i)); };
  H.cpx = (s, i) => { s.sub16(s.x, s.val16(i)); };
  H.cpy = (s, i) => { s.sub16(s.y, s.val16(i)); };
  const HANDLERS = H;

  const api = { CPU, Halt, decode };
  if (typeof module !== 'undefined' && module.exports) module.exports = api; else root.HC11 = api;
})(typeof self !== 'undefined' ? self : this);
