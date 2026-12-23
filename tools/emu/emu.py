# A small 68HC11 emulator: enough of the instruction set to run the firmware's own arithmetic
# routines on a chip image, so their results can be read instead of estimated.
import hc11
class Halt(Exception): pass
class CPU:
    def __init__(s,image):
        s.mem=bytearray(0x10000); s.mem[0x8000:]=image[-0x8000:]      # the chip is the top 32K; RAM and registers start at zero
        s.rom_lo=0x8000
        s.a=s.b=0; s.x=s.y=0; s.sp=0x03C0; s.pc=0; s.c=s.v=s.z=s.n=0; s.i=1
        s.steps=0; s.trace=None; s.writes={}
    # memory
    def r8(s,a): return s.mem[a&0xFFFF]
    def r16(s,a): return (s.mem[a&0xFFFF]<<8)|s.mem[(a+1)&0xFFFF]
    def w8(s,a,v):
        a&=0xFFFF
        if a>=s.rom_lo: raise Halt('write to ROM at %04X from %04X'%(a,s.pc))
        s.mem[a]=v&0xFF; s.writes[a]=s.pc
    def w16(s,a,v): s.w8(a,v>>8); s.w8(a+1,v)
    @property
    def d(s): return (s.a<<8)|s.b
    @d.setter
    def d(s,v): s.a=(v>>8)&0xFF; s.b=v&0xFF
    def push8(s,v): s.w8(s.sp,v); s.sp=(s.sp-1)&0xFFFF
    def pull8(s): s.sp=(s.sp+1)&0xFFFF; return s.r8(s.sp)
    def push16(s,v): s.push8(v); s.push8(v>>8)
    def pull16(s): h=s.pull8(); return (h<<8)|s.pull8()
    # flags
    def nz8(s,v): s.n=(v>>7)&1; s.z=int((v&0xFF)==0)
    def nz16(s,v): s.n=(v>>15)&1; s.z=int((v&0xFFFF)==0)
    def add8(s,x,y,c=0):
        r=x+y+c; s.c=int(r>0xFF); s.v=int(((x^r)&(y^r)&0x80)!=0); r&=0xFF; s.nz8(r); return r
    def sub8(s,x,y,c=0):
        r=x-y-c; s.c=int(r<0); s.v=int(((x^y)&(x^r)&0x80)!=0); r&=0xFF; s.nz8(r); return r
    def add16(s,x,y):
        r=x+y; s.c=int(r>0xFFFF); s.v=int(((x^r)&(y^r)&0x8000)!=0); r&=0xFFFF; s.nz16(r); return r
    def sub16(s,x,y):
        r=x-y; s.c=int(r<0); s.v=int(((x^y)&(x^r)&0x8000)!=0); r&=0xFFFF; s.nz16(r); return r
    def cond(s,mn):
        c,z,n,v=s.c,s.z,s.n,s.v
        return {'bra':1,'brn':0,'bhi':not(c or z),'bls':c or z,'bcc':not c,'bcs':c,'bne':not z,'beq':z,'bvc':not v,'bvs':v,'bpl':not n,'bmi':n,
                'bge':not(n^v),'blt':n^v,'bgt':not(z or (n^v)),'ble':z or (n^v)}[mn]
    def rmw(s,mn,v):
        if mn=='neg': r=(-v)&0xFF; s.c=int(r!=0); s.v=int(r==0x80); s.nz8(r)
        elif mn=='com': r=(~v)&0xFF; s.c=1; s.v=0; s.nz8(r)
        elif mn=='lsr': s.c=v&1; r=v>>1; s.nz8(r); s.v=s.n^s.c
        elif mn=='ror': c=v&1; r=(v>>1)|(s.c<<7); s.c=c; s.nz8(r); s.v=s.n^s.c
        elif mn=='asr': s.c=v&1; r=(v>>1)|(v&0x80); s.nz8(r); s.v=s.n^s.c
        elif mn=='asl': s.c=(v>>7)&1; r=(v<<1)&0xFF; s.nz8(r); s.v=s.n^s.c
        elif mn=='rol': c=(v>>7)&1; r=((v<<1)|s.c)&0xFF; s.c=c; s.nz8(r); s.v=s.n^s.c
        elif mn=='dec': r=(v-1)&0xFF; s.v=int(v==0x80); s.nz8(r)
        elif mn=='inc': r=(v+1)&0xFF; s.v=int(v==0x7F); s.nz8(r)
        elif mn=='tst': r=v; s.nz8(r); s.v=0; s.c=0
        elif mn=='clr': r=0; s.n=0; s.z=1; s.v=0; s.c=0
        else: raise Halt('rmw '+mn)
        return r
    def step(s):
        pc=s.pc; dd=hc11.dis1(s.mem,pc,0)
        if dd is None: raise Halt('undecodable at %04X: %02X'%(pc,s.mem[pc]))
        n,mn,mode,op,ex=dd; s.pc=(pc+n)&0xFFFF; s.steps+=1
        if s.trace is not None: s.trace.append(pc)
        ea=None
        if mode=='dir' or mode=='ext': ea=op
        elif mode=='indx': ea=(s.x+op)&0xFFFF
        elif mode=='indy': ea=(s.y+op)&0xFFFF
        def val8(): return op if mode=='imm' else s.r8(ea)
        def val16(): return op if mode=='imm' else s.r16(ea)
        if mode=='rel':
            if mn=='bsr': s.push16(s.pc); s.pc=op
            elif s.cond(mn): s.pc=op
            return
        if mn in('brset','brclr','bset','bclr'):
            m=ex[0]; v=s.r8(ea)
            if mn=='bset': r=v|m; s.w8(ea,r); s.nz8(r); s.v=0
            elif mn=='bclr': r=v&~m&0xFF; s.w8(ea,r); s.nz8(r); s.v=0
            elif mn=='brset':
                if ((~v)&m)==0: s.pc=ex[1]
            else:
                if (v&m)==0: s.pc=ex[1]
            return
        if mode=='inh':
            g=mn
            if g=='nop' or g=='test': return
            if g in('rts',): s.pc=s.pull16(); return
            if g=='rti':
                ccr=s.pull8(); s.b=s.pull8(); s.a=s.pull8(); s.x=s.pull16(); s.y=s.pull16(); s.pc=s.pull16(); s.c=ccr&1; s.v=(ccr>>1)&1; s.z=(ccr>>2)&1; s.n=(ccr>>3)&1; s.i=(ccr>>4)&1; return
            if g=='mul': s.d=s.a*s.b; s.c=(s.b>>7)&1; return
            if g=='idiv':
                if s.x==0: s.x=0xFFFF; s.c=1; return
                q,r=divmod(s.d,s.x); s.x=q; s.d=r; s.z=int(q==0); s.c=0; s.v=0; return
            if g=='fdiv':
                if s.x==0 or s.d>=s.x: s.v=int(s.x!=0 and s.d>=s.x); s.c=int(s.x==0); s.x=0xFFFF; return
                q,r=divmod(s.d<<16,s.x); s.x=q&0xFFFF; s.d=r&0xFFFF; s.z=int(s.x==0); s.c=0; s.v=0; return
            if g=='lsrd': v=s.d; s.c=v&1; v>>=1; s.d=v; s.n=0; s.z=int(v==0); s.v=s.c; return
            if g=='asld': v=s.d; s.c=(v>>15)&1; v=(v<<1)&0xFFFF; s.d=v; s.nz16(v); s.v=s.n^s.c; return
            if g=='xgdx': s.x,v=s.d,s.x; s.d=v; return
            if g=='xgdy': s.y,v=s.d,s.y; s.d=v; return
            if g=='abx': s.x=(s.x+s.b)&0xFFFF; return
            if g=='aby': s.y=(s.y+s.b)&0xFFFF; return
            if g=='aba': s.a=s.add8(s.a,s.b); return
            if g=='sba': s.a=s.sub8(s.a,s.b); return
            if g=='cba': s.sub8(s.a,s.b); return
            if g=='tab': s.b=s.a; s.nz8(s.b); s.v=0; return
            if g=='tba': s.a=s.b; s.nz8(s.a); s.v=0; return
            if g=='tap': s.c=s.a&1; s.v=(s.a>>1)&1; s.z=(s.a>>2)&1; s.n=(s.a>>3)&1; s.i=(s.a>>4)&1; return
            if g=='tpa': s.a=0xC0|s.c|(s.v<<1)|(s.z<<2)|(s.n<<3)|(s.i<<4); return
            if g=='inx': s.x=(s.x+1)&0xFFFF; s.z=int(s.x==0); return
            if g=='dex': s.x=(s.x-1)&0xFFFF; s.z=int(s.x==0); return
            if g=='iny': s.y=(s.y+1)&0xFFFF; s.z=int(s.y==0); return
            if g=='dey': s.y=(s.y-1)&0xFFFF; s.z=int(s.y==0); return
            if g=='ins': s.sp=(s.sp+1)&0xFFFF; return
            if g=='des': s.sp=(s.sp-1)&0xFFFF; return
            if g=='clc': s.c=0; return
            if g=='sec': s.c=1; return
            if g=='clv': s.v=0; return
            if g=='sev': s.v=1; return
            if g=='cli': s.i=0; return
            if g=='sei': s.i=1; return
            if g=='psha': s.push8(s.a); return
            if g=='pshb': s.push8(s.b); return
            if g=='pula': s.a=s.pull8(); return
            if g=='pulb': s.b=s.pull8(); return
            if g=='pshx': s.push16(s.x); return
            if g=='pshy': s.push16(s.y); return
            if g=='pulx': s.x=s.pull16(); return
            if g=='puly': s.y=s.pull16(); return
            if g=='tsx': s.x=(s.sp+1)&0xFFFF; return
            if g=='tsy': s.y=(s.sp+1)&0xFFFF; return
            if g=='txs': s.sp=(s.x-1)&0xFFFF; return
            if g=='tys': s.sp=(s.y-1)&0xFFFF; return
            if g[:-1] in('neg','com','lsr','ror','asr','asl','rol','dec','inc','tst','clr') and g[-1] in'ab':
                v=s.a if g[-1]=='a' else s.b; r=s.rmw(g[:-1],v)
                if g[:-1]!='tst':
                    if g[-1]=='a': s.a=r
                    else: s.b=r
                return
            raise Halt('unhandled '+g+' at %04X'%pc)
        if mn in('neg','com','lsr','ror','asr','asl','rol','dec','inc','tst','clr'):
            r=s.rmw(mn,s.r8(ea))
            if mn!='tst': s.w8(ea,r)
            return
        if mn=='jmp': s.pc=ea; return
        if mn=='jsr': s.push16(s.pc); s.pc=ea; return
        acc=mn[-1]
        base=mn[:-1]
        if base in('lda','sta','add','adc','sub','sbc','cmp','and','bit','eor','ora') and acc in'ab':
            cur=s.a if acc=='a' else s.b
            if base=='sta': s.w8(ea,cur); s.nz8(cur); s.v=0; return
            v=val8()
            if base=='lda': r=v; s.nz8(r); s.v=0
            elif base=='add': r=s.add8(cur,v)
            elif base=='adc': r=s.add8(cur,v,s.c)
            elif base=='sub': r=s.sub8(cur,v)
            elif base=='sbc': r=s.sub8(cur,v,s.c)
            elif base=='cmp': s.sub8(cur,v); return
            elif base=='and': r=cur&v; s.nz8(r); s.v=0
            elif base=='bit': s.nz8(cur&v); s.v=0; return
            elif base=='eor': r=cur^v; s.nz8(r); s.v=0
            elif base=='ora': r=cur|v; s.nz8(r); s.v=0
            if acc=='a': s.a=r
            else: s.b=r
            return
        if mn=='ldd': s.d=val16(); s.nz16(s.d); s.v=0; return
        if mn=='ldx': s.x=val16(); s.nz16(s.x); s.v=0; return
        if mn=='ldy': s.y=val16(); s.nz16(s.y); s.v=0; return
        if mn=='lds': s.sp=val16(); return
        if mn=='std': s.w16(ea,s.d); s.nz16(s.d); s.v=0; return
        if mn=='stx': s.w16(ea,s.x); s.nz16(s.x); s.v=0; return
        if mn=='sty': s.w16(ea,s.y); s.nz16(s.y); s.v=0; return
        if mn=='sts': s.w16(ea,s.sp); return
        if mn=='addd': s.d=s.add16(s.d,val16()); return
        if mn=='subd': s.d=s.sub16(s.d,val16()); return
        if mn=='cpd': s.sub16(s.d,val16()); return
        if mn=='cpx': s.sub16(s.x,val16()); return
        if mn=='cpy': s.sub16(s.y,val16()); return
        raise Halt('unhandled %s %s at %04X'%(mn,mode,pc))
    def call(s,addr,maxsteps=200000,stop=()):
        """run a subroutine to its return (or to one of the stop addresses)"""
        s.sp=0x03C0; s.push16(0x7FF0); s.pc=addr; n=0
        while s.pc!=0x7FF0 and s.pc not in stop:
            s.step(); n+=1
            if n>maxsteps: raise Halt('ran too long, pc %04X'%s.pc)
        return n
    def run(s,addr,stop,maxsteps=200000):
        s.pc=addr; n=0
        while s.pc not in stop:
            s.step(); n+=1
            if n>maxsteps: raise Halt('ran too long, pc %04X'%s.pc)
        return n
