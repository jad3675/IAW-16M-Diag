# Minimal 68HC11 disassembler: enough for instruction lengths, operands and control flow.
INH={0x00:'test',0x01:'nop',0x02:'idiv',0x03:'fdiv',0x04:'lsrd',0x05:'asld',0x06:'tap',0x07:'tpa',0x08:'inx',0x09:'dex',0x0A:'clv',0x0B:'sev',0x0C:'clc',0x0D:'sec',0x0E:'cli',0x0F:'sei',
0x10:'sba',0x11:'cba',0x16:'tab',0x17:'tba',0x19:'daa',0x1B:'aba',0x30:'tsx',0x31:'ins',0x32:'pula',0x33:'pulb',0x34:'des',0x35:'txs',0x36:'psha',0x37:'pshb',0x38:'pulx',0x39:'rts',0x3A:'abx',0x3B:'rti',0x3C:'pshx',0x3D:'mul',0x3E:'wai',0x3F:'swi',
0x40:'nega',0x43:'coma',0x44:'lsra',0x46:'rora',0x47:'asra',0x48:'asla',0x49:'rola',0x4A:'deca',0x4C:'inca',0x4D:'tsta',0x4F:'clra',
0x50:'negb',0x53:'comb',0x54:'lsrb',0x56:'rorb',0x57:'asrb',0x58:'aslb',0x59:'rolb',0x5A:'decb',0x5C:'incb',0x5D:'tstb',0x5F:'clrb',0x8F:'xgdx',0xCF:'stop'}
REL={0x20:'bra',0x21:'brn',0x22:'bhi',0x23:'bls',0x24:'bcc',0x25:'bcs',0x26:'bne',0x27:'beq',0x28:'bvc',0x29:'bvs',0x2A:'bpl',0x2B:'bmi',0x2C:'bge',0x2D:'blt',0x2E:'bgt',0x2F:'ble',0x8D:'bsr'}
MEM={0x0:'neg',0x3:'com',0x4:'lsr',0x6:'ror',0x7:'asr',0x8:'asl',0x9:'rol',0xA:'dec',0xC:'inc',0xD:'tst',0xE:'jmp',0xF:'clr'}
ACCA={0:'suba',1:'cmpa',2:'sbca',3:'subd',4:'anda',5:'bita',6:'ldaa',7:'staa',8:'eora',9:'adca',0xA:'oraa',0xB:'adda',0xC:'cpx',0xD:'jsr',0xE:'lds',0xF:'sts'}
ACCB={0:'subb',1:'cmpb',2:'sbcb',3:'addd',4:'andb',5:'bitb',6:'ldab',7:'stab',8:'eorb',9:'adcb',0xA:'orab',0xB:'addb',0xC:'ldd',0xD:'std',0xE:'ldx',0xF:'stx'}
def dis1(m,pc,base=0):
    """returns (len, mnem, mode, operand, extra) or None. m indexed by address-base."""
    g=lambda a: m[a-base]
    try:
        op=g(pc); p=pc; pre=None
        if op in (0x18,0x1A,0xCD): pre=op; p+=1; op=g(p)
        n=p-pc+1
        idx='y' if pre in (0x18,0xCD) else 'x'
        def fix(mn):
            if pre==0x18: return {'inx':'iny','dex':'dey','tsx':'tsy','txs':'tys','pulx':'puly','abx':'aby','pshx':'pshy','xgdx':'xgdy','cpx':'cpy','ldx':'ldy','stx':'sty'}.get(mn,mn)
            if pre==0x1A: return {'subd':'cpd','cpx':'cpy','ldx':'ldy','stx':'sty'}.get(mn,mn)
            if pre==0xCD: return {'subd':'cpd'}.get(mn,mn)
            return mn
        if pre==0x1A: idx='x'
        if op in INH:
            if pre and op not in (0x08,0x09,0x30,0x35,0x38,0x3A,0x3C,0x8F): return None
            if pre and pre!=0x18: return None
            return (n,fix(INH[op]),'inh',None,None)
        if op in REL:
            if pre: return None
            r=g(p+1); r=r-256 if r>127 else r
            return (n+1,REL[op],'rel',(p+2+r)&0xFFFF,None)
        if op in (0x12,0x13,0x14,0x15):
            if pre: return None
            mn=['brset','brclr','bset','bclr'][op-0x12]
            if op<0x14:
                r=g(p+3); r=r-256 if r>127 else r
                return (n+3,mn,'dir',g(p+1),(g(p+2),(p+4+r)&0xFFFF))
            return (n+2,mn,'dir',g(p+1),(g(p+2),None))
        if op in (0x1C,0x1D,0x1E,0x1F):
            if pre not in (None,0x18): return None
            mn=['bset','bclr','brset','brclr'][op-0x1C]
            if op>=0x1E:
                r=g(p+3); r=r-256 if r>127 else r
                return (n+3,mn,'ind'+idx,g(p+1),(g(p+2),(p+4+r)&0xFFFF))
            return (n+2,mn,'ind'+idx,g(p+1),(g(p+2),None))
        hi=op>>4; lo=op&15
        if hi==6 and lo in MEM:
            if pre not in (None,0x18): return None
            return (n+1,MEM[lo],'ind'+idx,g(p+1),None)
        if hi==7 and lo in MEM:
            if pre: return None
            return (n+2,MEM[lo],'ext',(g(p+1)<<8)|g(p+2),None)
        if hi>=8:
            tab=ACCA if hi<0xC else ACCB; mn=tab[lo]; mode=['imm','dir','ind','ext'][(hi-8)%4]
            if mode=='imm':
                if mn in ('staa','stab','jsr','sts','std','stx'): return None
                wide = mn in ('subd','cpx','lds','addd','ldd','ldx')
                if pre==0x18 and op not in (0x8C,0xCE): return None
                if pre==0x1A and op!=0x83: return None
                if pre==0xCD: return None
                return (n+(2 if wide else 1),fix(mn),'imm',((g(p+1)<<8)|g(p+2)) if wide else g(p+1),None)
            if mode=='dir':
                if pre==0x18 and op not in (0x9C,0xDE,0xDF): return None
                if pre==0x1A and op!=0x93: return None
                if pre==0xCD: return None
                return (n+1,fix(mn),'dir',g(p+1),None)
            if mode=='ext':
                if pre==0x18 and op not in (0xBC,0xFE,0xFF): return None
                if pre==0x1A and op!=0xB3: return None
                if pre==0xCD: return None
                return (n+2,fix(mn),'ext',(g(p+1)<<8)|g(p+2),None)
            if mode=='ind':
                if pre==0x1A and op not in (0xA3,0xAC,0xEE,0xEF): return None
                if pre==0xCD and op not in (0xA3,0xAC,0xEE,0xEF): return None
                mn2=mn
                if pre==0x18: mn2={'cpx':'cpy','ldx':'ldy','stx':'sty'}.get(mn,mn) if op in (0xAC,0xEE,0xEF) else mn
                elif pre==0x1A: mn2={'subd':'cpd','cpx':'cpy','ldx':'ldy','stx':'sty'}[mn]
                elif pre==0xCD: mn2={'subd':'cpd','cpx':'cpx','ldx':'ldx','stx':'stx'}[mn]
                return (n+1,mn2,'ind'+idx,g(p+1),None)
        return None
    except IndexError:
        return None

def trace(m,base,entries):
    """recursive descent; returns dict addr -> instruction tuple"""
    seen={}; work=list(entries)
    while work:
        pc=work.pop()
        while base<=pc<0x10000 and pc not in seen:
            d=dis1(m,pc,base)
            if d is None: break
            seen[pc]=d
            n,mn,mode,opnd,extra=d
            if mode=='rel': work.append(opnd)
            if extra and extra[1] is not None: work.append(extra[1])
            if mn in ('jsr','jmp') and mode=='ext' and opnd>=0x8000: work.append(opnd)
            if mn in ('rts','rti','swi','stop') or mn in ('bra',) or (mn=='jmp'): break
            pc+=n
    return seen
