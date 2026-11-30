// Hand written examples of every form A64Decoder covers, in the shapes IL2CPP
// output uses. Assembled with GNU as; the reference text comes from llvm-objdump.
.text
.globl start
start:
// prologue / epilogue
 stp x29, x30, [sp, #-16]!
 stp x29, x30, [sp, #-0x60]!
 stp x28, x27, [sp, #16]
 stp x26, x25, [sp, #0x20]
 stp x24, x23, [sp, #48]
 stp x22, x21, [sp, #64]
 stp x20, x19, [sp, #80]
 mov x29, sp
 add x29, sp, #0x50
 sub sp, sp, #0x40
 sub sp, sp, #0x1, lsl #12
 add sp, sp, #0x40
 ldp x20, x19, [sp, #80]
 ldp x29, x30, [sp], #16
 ldp x29, x30, [sp], #0x60
 ret
 ret x1
 stp d9, d8, [sp, #-0x30]!
 ldp d9, d8, [sp], #0x30
 stp s0, s1, [x0, #8]
 ldp q0, q1, [x1, #32]
 stp q0, q0, [x0]
 stp q2, q3, [sp, #-0x40]!
 ldp q2, q3, [sp], #0x40
 stp xzr, xzr, [x0, #16]
 stp wzr, wzr, [x8, #-8]
 ldp w8, w9, [x0]
 ldpsw x0, x1, [x2, #8]
 ldpsw x0, x1, [x2], #8
 ldpsw x0, x1, [x2, #-8]!
 ldnp x0, x1, [x2, #16]
 stnp q0, q1, [x2, #32]
 ldnp d0, d1, [x2]
// moves
 mov x0, x1
 mov w0, w1
 mov x0, xzr
 mov w19, wzr
 mov w0, #1
 mov w0, #0
 mov x0, #0x10
 mov x0, #-1
 mov w0, #-1
 mov w0, #-2
 mov x0, #-0x10
 mov w0, #0x12340000
 mov x0, #0x1234000000000000
 mov x8, #0xffff
 movz x0, #0, lsl #16
 movn w0, #0xffff
 movn x0, #0, lsl #32
 movk x0, #0x1234, lsl #16
 movk x0, #0xbeef
 movk w1, #0x3f80, lsl #16
 movk x9, #0xffff, lsl #48
 mov w0, #0xff00ff
 mov x0, #0x5555555555555555
 mov w8, #0x80808080
 orr w0, wzr, #0xff
 orr x0, xzr, #0xffff0000ffff0000
 mov x0, sp
 mov sp, x0
 mov w0, wsp
 mvn w0, w1
 mvn x0, x1, lsl #3
// add / sub
 add x0, x1, #0x10
 add w0, w1, #4095
 add x0, x1, #1, lsl #12
 adds x0, x1, #2
 sub x0, x1, #0x18
 subs w8, w8, #1
 cmp w8, #1
 cmp x0, #0
 cmp x0, #0xfff
 cmp sp, #16
 cmn w0, #1
 cmn x0, #5, lsl #12
 add x0, x1, x2
 add x0, x1, x2, lsl #3
 add w0, w1, w2, lsr #2
 add x0, x1, x2, asr #63
 adds x8, x9, x10
 sub x0, x1, x2
 sub w0, w1, w2, lsl #1
 subs x0, x1, x2
 cmp x0, x1
 cmp w8, w9
 cmp x8, x9, lsl #2
 cmn x0, x1
 neg x0, x1
 neg w0, w1, lsl #2
 negs x0, x1
 add x0, x1, w2, uxtw
 add x0, x1, w2, sxtw #2
 add x0, sp, w1, uxtw #3
 add x0, sp, x1
 add x0, sp, x1, lsl #2
 add sp, sp, x1
 add w0, wsp, w1
 add x0, x1, w2, uxtb
 add x0, x1, w2, sxth #1
 sub x0, x1, w2, sxtw
 cmp x0, w1, uxtw
 cmp x0, w1, sxtw #2
 cmn w0, w1, uxtb
 cmp sp, x1
 subs x0, sp, x1
 adc x0, x1, x2
 adcs w0, w1, w2
 sbc x0, x1, x2
 sbcs x0, x1, x2
 ngc x0, x1
 ngcs w0, w1
// logical
 and x0, x1, #0xff
 and w0, w1, #0x1
 and x0, x1, #0xfffffffffffffff0
 and w0, w0, #0xfffffffc
 orr x0, x1, #0x8000000000000000
 eor w0, w1, #0x80000000
 ands w0, w1, #0xff
 tst w0, #0x1
 tst x0, #0x7
 tst w8, #0xff
 and x0, x1, x2
 and w0, w1, w2, lsl #4
 orr x0, x1, x2
 orr w0, w1, w2, ror #8
 orr x0, xzr, x1, lsl #3
 eor x0, x1, x2
 eor w0, w1, w2, asr #3
 ands x0, x1, x2
 tst x0, x1
 tst w0, w1, lsl #2
 bic x0, x1, x2
 bics w0, w1, w2
 orn x0, x1, x2
 eon w0, w1, w2
 and x0, x1, x2, lsr #0
// shifts and bitfields
 lsl x0, x1, #3
 lsl w0, w1, #31
 lsl w0, w1, #1
 lsr x0, x1, #3
 lsr w0, w1, #31
 asr x0, x1, #63
 asr w0, w1, #2
 ror x0, x1, #3
 ror w0, w1, #31
 extr x0, x1, x2, #3
 extr w0, w1, w2, #16
 lsl x0, x1, x2
 lsl w0, w1, w2
 lsr x0, x1, x2
 asr w0, w1, w2
 ror x0, x1, x2
 sxtw x0, w1
 sxth x0, w1
 sxtb w0, w1
 sxtb x0, w1
 uxtb w0, w1
 uxth w0, w1
 ubfx x0, x1, #4, #8
 ubfx w0, w1, #1, #1
 ubfx x0, x1, #0, #8
 ubfx x0, x1, #0, #32
 ubfiz x0, x1, #2, #30
 ubfiz w0, w1, #3, #4
 sbfx x0, x1, #4, #8
 sbfiz x0, x1, #3, #32
 sbfiz w0, w1, #1, #3
 bfi x0, x1, #8, #8
 bfi w0, w1, #0, #1
 bfxil x0, x1, #0, #8
 bfxil w0, w1, #4, #4
 bfc x0, #4, #8
// multiply / divide
 mul x0, x1, x2
 mul w0, w1, w2
 madd x0, x1, x2, x3
 msub w0, w1, w2, w3
 mneg x0, x1, x2
 smull x0, w1, w2
 umull x0, w1, w2
 smaddl x0, w1, w2, x3
 umaddl x0, w1, w2, x3
 smsubl x0, w1, w2, x3
 umsubl x0, w1, w2, x3
 smnegl x0, w1, w2
 umnegl x0, w1, w2
 smulh x0, x1, x2
 umulh x0, x1, x2
 udiv w0, w1, w2
 sdiv x0, x1, x2
 rbit w0, w1
 rev x0, x1
 rev w0, w1
 rev16 w0, w1
 rev32 x0, x1
 clz x0, x1
 cls w0, w1
// conditional
 csel x0, x1, x2, ne
 csel w0, w1, w2, lt
 csinc x0, x1, x2, eq
 csinv w0, w1, w2, gt
 csneg x0, x1, x2, ge
 cset w0, eq
 cset x0, hi
 csetm w0, ne
 cinc w0, w1, lt
 cinv x0, x1, ge
 cneg w0, w1, mi
 csel x0, x1, x1, al
 csinc w0, wzr, wzr, al
 ccmp w8, #1, #4, ne
 ccmp x0, x1, #0, eq
 ccmn w0, #3, #2, lo
 ccmn x0, x1, #15, hs
// branches
 b start
 bl start
 b.eq start
 b.ne start
 b.hs start
 b.lo start
 b.mi start
 b.pl start
 b.vs start
 b.vc start
 b.hi start
 b.ls start
 b.ge start
 b.lt start
 b.gt start
 b.le start
 b.al start
 b.nv start
 cbz w0, start
 cbz x19, start
 cbnz w8, start
 cbnz x0, start
 tbz w0, #3, start
 tbz x0, #63, start
 tbnz w8, #0, start
 tbnz x1, #32, start
 br x17
 br x9
 blr x8
 blr x30
 b forward
 bl forward
 cbz x0, forward
 tbnz w1, #5, forward
 b.gt forward
 adr x0, start
 adr x1, forward
 adrp x8, start
 adrp x0, forward
 ldr x0, start
 ldr w1, forward
 ldr d0, start
 ldr q1, forward
 ldr s2, start
 ldrsw x3, forward
 prfm pldl1keep, start
 prfm pstl2strm, forward
// loads and stores, unsigned offset
 ldr x8, [x19, #24]
 ldr x0, [x0]
 ldr w8, [x8, #0xe0]
 ldr w0, [sp, #4]
 ldrb w8, [x8, #0x10a]
 ldrb w0, [x0]
 ldrh w9, [x1, #2]
 ldrsb w0, [x1, #1]
 ldrsb x0, [x1, #1]
 ldrsh w0, [x1, #2]
 ldrsh x0, [x1, #4]
 ldrsw x0, [x1, #8]
 ldr s0, [x0, #0x10]
 ldr d1, [x8, #0x18]
 ldr q2, [sp, #0x20]
 ldr h3, [x0, #2]
 ldr b4, [x0, #1]
 str x0, [x1, #0x10]
 str wzr, [x8, #0x18]
 str xzr, [sp, #8]
 strb w8, [x19, #0x30]
 strh w0, [x1, #6]
 str s0, [x19, #0x2c]
 str d0, [sp, #8]
 str q0, [sp, #32]
 str b0, [x0]
 str h0, [x0, #4]
 prfm pldl1keep, [x0]
 prfm pldl2strm, [x1, #64]
 prfm pstl1keep, [x0, #8]
 ldr x0, [x1, #32760]
// unscaled
 ldur x0, [x29, #-8]
 ldur w0, [x1, #1]
 ldur q0, [x0, #-16]
 ldur d0, [x29, #-24]
 stur x0, [x29, #-16]
 stur wzr, [x0, #-4]
 sturb w0, [x1, #-1]
 sturh w0, [x1, #3]
 ldurb w0, [x1, #-1]
 ldurh w0, [x1, #-2]
 ldursb x0, [x1, #-3]
 ldursh w0, [x1, #-5]
 ldursw x0, [x1, #-12]
 ldur x0, [x1]
 stur s0, [x1, #-4]
 prfum pldl1keep, [x0, #-8]
// pre / post index
 ldr x0, [x1, #8]!
 ldr x0, [x1], #8
 str x0, [sp, #-16]!
 str x19, [sp, #-32]!
 ldr x19, [sp], #32
 ldrb w0, [x1], #1
 strb w0, [x1, #1]!
 ldrh w0, [x1], #-2
 ldrsw x0, [x1], #4
 str d8, [sp, #-16]!
 ldr d8, [sp], #16
 str q0, [x0], #16
 ldr s0, [x0, #4]!
 ldr x0, [x1, #0]!
 ldr x0, [x1], #0
// unprivileged
 ldtr x0, [x1, #8]
 sttrb w0, [x1]
 ldtrsw x0, [x1, #-4]
// register offset
 ldr x0, [x1, x2, lsl #3]
 ldr x0, [x1, x2]
 ldr w0, [x1, x2, lsl #2]
 ldr w0, [x1, w2, uxtw #2]
 ldr w0, [x1, w2, sxtw #2]
 ldr x0, [x1, w2, sxtw]
 ldr x0, [x1, w2, uxtw]
 ldr x0, [x1, x2, sxtx #3]
 ldr x0, [x1, x2, sxtx]
 ldrb w0, [x1, w2, uxtw]
 ldrb w0, [x1, x2]
 ldrb w0, [x1, x2, lsl #0]
 ldrb w0, [x1, w2, sxtw #0]
 ldrh w0, [x1, x2, lsl #1]
 ldrsh x0, [x1, w2, sxtw #1]
 ldrsb w0, [x1, x2]
 ldrsw x0, [x1, x2, lsl #2]
 str x0, [x1, x2, lsl #3]
 strb w0, [x1, x2]
 str s0, [x1, x2, lsl #2]
 ldr d0, [x1, w2, sxtw #3]
 ldr q0, [x1, x2, lsl #4]
 ldr q0, [x1, x2]
 str h0, [x1, x2, lsl #1]
 ldr b0, [x1, x2]
 prfm pldl1keep, [x1, x2]
 ldr x0, [sp, x1, lsl #3]
// exclusives and ordered
 ldxr x0, [x1]
 ldxr w0, [x1]
 ldaxr x8, [x0]
 ldaxrb w8, [x0]
 ldxrh w0, [sp]
 stxr w9, x1, [x0]
 stlxr w9, w1, [x0]
 stlxrb w2, w1, [x0]
 stxrh w2, w1, [x0]
 ldar x0, [x1]
 ldar w0, [x1]
 ldarb w0, [x1]
 ldarh w0, [x1]
 stlr x1, [x0]
 stlr w1, [sp]
 stlrb w1, [x0]
 ldxp x0, x1, [x2]
 ldaxp w0, w1, [x2]
 stxp w3, x0, x1, [x2]
 stlxp w3, w0, w1, [x2]
// LSE atomics
 ldadd w1, w2, [x0]
 ldaddal x1, x2, [x0]
 ldaddalb w1, w2, [sp]
 ldclrl w1, w2, [x0]
 ldeora x1, x2, [x0]
 ldsetal w1, w2, [x0]
 ldsmax x1, x2, [x0]
 ldumin w1, w2, [x0]
 stadd w1, [x0]
 staddl x1, [x0]
 stclrh w1, [x0]
 swp w1, w2, [x0]
 swpal x1, x2, [x0]
 swplb w1, w2, [x0]
 cas w0, w1, [x2]
 casal x0, x1, [x2]
 casa w0, w1, [x2]
 casl x0, x1, [sp]
 casab w0, w1, [x2]
 caslh w0, w1, [x2]
 ldapr x0, [x1]
 ldaprb w0, [x1]
 mrs x0, tpidr2_el0
// floating point
 fmov s0, #1.0
 fmov d0, #-2.0
 fmov s1, #0.5
 fmov d1, #0.125
 fmov s2, #31.0
 fmov d3, #1.5
 fmov h0, #1.0
 fmov s0, s1
 fmov d0, d1
 fmov s0, w1
 fmov w0, s1
 fmov d0, x1
 fmov x0, d1
 fmov x0, v1.d[1]
 fmov v1.d[1], x0
 fmov h0, w1
 fmov w0, h1
 fabs s0, s1
 fneg d0, d1
 fsqrt s0, s1
 fadd s0, s1, s2
 fadd d0, d1, d2
 fsub s0, s1, s2
 fmul d0, d1, d2
 fdiv s0, s1, s2
 fmax s0, s1, s2
 fmin d0, d1, d2
 fmaxnm s0, s1, s2
 fminnm d0, d1, d2
 fnmul s0, s1, s2
 fadd h0, h1, h2
 fmadd s0, s1, s2, s3
 fmsub d0, d1, d2, d3
 fnmadd s0, s1, s2, s3
 fnmsub d0, d1, d2, d3
 fcmp s0, s1
 fcmp d0, #0.0
 fcmp s0, #0.0
 fcmpe d0, d1
 fcmpe s0, #0.0
 fccmp s0, s1, #0, eq
 fccmpe d0, d1, #4, ne
 fcsel s0, s1, s2, eq
 fcsel d0, d1, d2, gt
 fcvt d0, s1
 fcvt s0, d1
 fcvt h0, s1
 fcvt s0, h1
 fcvt d0, h1
 fcvt h0, d1
 frintm s0, s1
 frintp d0, d1
 frintz s0, s1
 frinta d0, d1
 frintn s0, s1
 frintx d0, d1
 frinti s0, s1
 scvtf s0, w1
 scvtf d0, x1
 scvtf d0, w1
 scvtf s0, x1
 ucvtf s0, w1
 ucvtf d0, x1
 fcvtzs w0, s1
 fcvtzs x0, d1
 fcvtzs w0, d1
 fcvtzu w0, s1
 fcvtzu x0, d1
 fcvtns w0, s1
 fcvtnu x0, d1
 fcvtps w0, s1
 fcvtpu x0, d1
 fcvtms w0, d1
 fcvtmu x0, s1
 fcvtas w0, s1
 fcvtau x0, d1
 scvtf s0, w1, #16
 scvtf d0, x1, #32
 ucvtf s0, x1, #1
 fcvtzs w0, s1, #8
 fcvtzu x0, d1, #64
// simd
 movi v0.2d, #0
 movi v0.2d, #0xff00ff00ff00ff00
 movi d0, #0
 movi d1, #0xff
 movi v0.16b, #0x1
 movi v0.8b, #0xff
 movi v0.4s, #0x1
 movi v0.4s, #0x1, lsl #8
 movi v0.2s, #0x7f, lsl #24
 movi v0.8h, #0x1
 movi v0.4h, #0x2, lsl #8
 movi v0.4s, #0x1, msl #8
 movi v0.2s, #0x1, msl #16
 mvni v0.4s, #0x1
 mvni v0.2s, #0x80, lsl #24
 mvni v0.8h, #0x1, lsl #8
 mvni v0.4s, #0x3, msl #16
 fmov v0.4s, #1.0
 fmov v0.2s, #-0.5
 fmov v0.2d, #2.0
 mov v0.16b, v1.16b
 mov v0.8b, v1.8b
 orr v0.16b, v1.16b, v2.16b
 and v0.16b, v1.16b, v2.16b
 eor v0.8b, v1.8b, v2.8b
 bic v0.16b, v1.16b, v2.16b
 orn v0.16b, v1.16b, v2.16b
 bsl v0.16b, v1.16b, v2.16b
 bit v0.8b, v1.8b, v2.8b
 bif v0.16b, v1.16b, v2.16b
 dup v0.4s, w1
 dup v0.2d, x1
 dup v0.16b, w1
 dup v0.8h, w1
 dup v0.2s, w8
 dup v0.4s, v1.s[1]
 dup v0.2d, v1.d[0]
 dup v0.8b, v1.b[7]
 mov v0.s[1], w1
 mov v0.d[1], x1
 mov v0.b[3], w1
 mov v0.h[2], w1
 mov v0.s[1], v1.s[0]
 mov v0.d[0], v1.d[1]
 mov v2.b[15], v3.b[0]
 mov w0, v1.s[1]
 mov x0, v1.d[1]
 umov w0, v1.b[1]
 umov w0, v1.h[3]
 smov w0, v1.b[1]
 smov x0, v1.h[3]
 smov x0, v1.s[1]
// system
 nop
 yield
 wfe
 wfi
 sev
 sevl
 hint #0x22
 hint #0x7f
 paciasp
 autiasp
 bti c
 dmb ish
 dmb ishld
 dmb ishst
 dmb sy
 dsb sy
 dsb ish
 isb
 clrex
 mrs x8, tpidr_el0
 mrs x0, tpidrro_el0
 msr tpidr_el0, x0
 mrs x0, nzcv
 msr nzcv, x1
 mrs x1, fpcr
 msr fpcr, x1
 mrs x2, fpsr
 mrs x0, cntvct_el0
 mrs x0, cntfrq_el0
 brk #0
 brk #0x3e8
 brk #1
 svc #0
 svc #0x80
 hlt #0
 udf #0
 udf #0x1234
forward:
 nop
