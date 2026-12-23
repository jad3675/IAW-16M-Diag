"""A small two-pass 68HC11 assembler for patches: the instructions the patches use, nothing more.

A program is a list of lines, each a tuple: ('label',) to define a label, or (mnemonic, operand...).
Operands: an int is an address (direct if it fits a byte and the instruction has a direct form,
else extended); ('#', n) is immediate; ('x', n) is indexed by X; a str is a label (an address, or
a branch target)."""

DIR_EXT_IMM_IDX = {   # mnemonic: (imm, dir, ext, indx), None where the form does not exist
    'ldaa': (0x86, 0x96, 0xB6, 0xA6), 'ldab': (0xC6, 0xD6, 0xF6, 0xE6),
    'staa': (None, 0x97, 0xB7, 0xA7), 'stab': (None, 0xD7, 0xF7, 0xE7),
    'cmpa': (0x81, 0x91, 0xB1, 0xA1), 'cmpb': (0xC1, 0xD1, 0xF1, 0xE1),
    'adda': (0x8B, 0x9B, 0xBB, 0xAB), 'addb': (0xCB, 0xDB, 0xFB, 0xEB),
    'anda': (0x84, 0x94, 0xB4, 0xA4), 'andb': (0xC4, 0xD4, 0xF4, 0xE4),
    'bita': (0x85, 0x95, 0xB5, 0xA5), 'bitb': (0xC5, 0xD5, 0xF5, 0xE5),
    'ldd': (0xCC, 0xDC, 0xFC, 0xEC), 'std': (None, 0xDD, 0xFD, 0xED),
    'ldx': (0xCE, 0xDE, 0xFE, 0xEE), 'stx': (None, 0xDF, 0xFF, 0xEF),
}
WORD_IMM = {'ldd', 'ldx'}
EXT_ONLY = {'jmp': 0x7E, 'jsr': 0xBD, 'inc': 0x7C, 'dec': 0x7A, 'clr': 0x7F, 'tst': 0x7D}
INHERENT = {'rti': 0x3B, 'rts': 0x39, 'inca': 0x4C, 'deca': 0x4A, 'clra': 0x4F, 'clrb': 0x5F,
            'tsta': 0x4D, 'tstb': 0x5D, 'tab': 0x16, 'tba': 0x17, 'abx': 0x3A, 'psha': 0x36, 'pula': 0x32,
            'pshb': 0x37, 'pulb': 0x33, 'nop': 0x01, 'sei': 0x0F, 'cli': 0x0E, 'nega': 0x40}
BRANCH = {'bra': 0x20, 'bhi': 0x22, 'bls': 0x23, 'bcc': 0x24, 'bcs': 0x25, 'bne': 0x26, 'beq': 0x27,
          'bpl': 0x2A, 'bmi': 0x2B}
BITS = {'bset': 0x14, 'bclr': 0x15, 'brset': 0x12, 'brclr': 0x13}

def size(line):
    op = line[0]
    if op in INHERENT: return 1
    if op in BRANCH: return 2
    if op in ('bset', 'bclr'): return 3
    if op in ('brset', 'brclr'): return 4
    if op in EXT_ONLY: return 3
    if op == 'db': return len(line[1])
    if op in DIR_EXT_IMM_IDX:
        a = line[1]
        if isinstance(a, tuple) and a[0] == '#': return 3 if op in WORD_IMM else 2
        if isinstance(a, tuple) and a[0] == 'x': return 2
        if isinstance(a, int) and a < 0x100 and DIR_EXT_IMM_IDX[op][1] is not None: return 2
        return 3
    raise ValueError('unknown instruction %r' % (line,))

def assemble(prog, org):
    labels, pc = {}, org
    for line in prog:
        if len(line) == 1 and line[0] not in INHERENT:
            assert line[0] not in labels, 'label %s twice' % line[0]
            labels[line[0]] = pc
        else:
            pc += size(line)
    out = bytearray(); pc = org
    def val(v): return labels[v] if isinstance(v, str) else v
    for line in prog:
        if len(line) == 1 and line[0] not in INHERENT:
            continue
        op = line[0]; n = size(line)
        if op in INHERENT: code = [INHERENT[op]]
        elif op in BRANCH:
            rel = val(line[1]) - (pc + 2); assert -128 <= rel <= 127, 'branch out of range at %04X' % pc
            code = [BRANCH[op], rel & 0xFF]
        elif op in ('bset', 'bclr'):
            a = val(line[1]); assert a < 0x100
            code = [BITS[op], a, line[2]]
        elif op in ('brset', 'brclr'):
            a = val(line[1]); assert a < 0x100
            rel = val(line[3]) - (pc + 4); assert -128 <= rel <= 127, 'branch out of range at %04X' % pc
            code = [BITS[op], a, line[2], rel & 0xFF]
        elif op in EXT_ONLY:
            a = val(line[1]); code = [EXT_ONLY[op], a >> 8, a & 0xFF]
        elif op == 'db':
            code = list(line[1])
        else:
            imm, dr, ext, idx = DIR_EXT_IMM_IDX[op]; a = line[1]
            if isinstance(a, tuple) and a[0] == '#':
                v = val(a[1])
                code = [imm, v >> 8 & 0xFF, v & 0xFF] if op in WORD_IMM else [imm, v & 0xFF]
            elif isinstance(a, tuple) and a[0] == 'x':
                code = [idx, a[1]]
            else:
                a = val(a)
                code = [dr, a] if n == 2 else [ext, a >> 8, a & 0xFF]
        assert len(code) == n, (line, code)
        out += bytes(code); pc += n
    return bytes(out), labels
