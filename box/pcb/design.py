"""Parts and nets for the daughter box PCB, rev B. One list feeds the schematic, the board,
the parts lists and the JLCPCB order files.

Rev B is built to be assembled complete by JLCPCB: the ADC and RS-232 chips sit on the board
instead of breakout boards, nearly everything is surface mount, and every wire lands on a
screw terminal. Rev A (breakouts on headers, wire pads) is in git history at 616f3d3.

Pin numbers are the footprint's pad numbers, checked against the data sheets:
  L9637D (SOIC-8):   1 RX, 2 LO, 3 VCC, 4 TX, 5 GND, 6 K, 7 VS, 8 LI
  ADS1115 (VSSOP-10): 1 ADDR, 2 ALERT, 3 GND, 4-7 AIN0-3, 8 VDD, 9 SDA, 10 SCL
  MAX3232 (SOIC-16): 1 C1+, 2 V+, 3 C1-, 4 C2+, 5 C2-, 6 V-, 7 T2OUT, 8 R2IN, 9 R2OUT,
                     10 T2IN, 11 T1IN, 12 R1OUT, 13 R1IN, 14 T1OUT, 15 GND, 16 VCC
  K7803-1000R3 (SIP-3, pin-compatible with the TSR 1): 1 Vin, 2 GND, 3 Vout
  Diodes: pad 1 is the cathode. Electrolytic: pad 1 is +. LED: pad 1 is the cathode.
"""

FP = "/usr/share/kicad/footprints"

R0805 = "Resistor_SMD:R_0805_2012Metric"
C0805 = "Capacitor_SMD:C_0805_2012Metric"
C1206 = "Capacitor_SMD:C_1206_3216Metric"
TERM = "TerminalBlock_Phoenix:TerminalBlock_Phoenix_PT-1,5-2-3.5-H_1x02_P3.50mm_Horizontal"
SJ_CLOSED = "Jumper:SolderJumper-2_P1.3mm_Bridged_RoundedPad1.0x1.5mm"
SJ_OPEN = "Jumper:SolderJumper-2_P1.3mm_Open_RoundedPad1.0x1.5mm"
TP = "TestPoint:TestPoint_Pad_D1.5mm"

# LCSC (JLCPCB) part for each value + footprint. Stock checked 2026-12-14.
LCSC = {
    ("ESP32-WROOM-32E", "RF_Module:ESP32-WROOM-32E"): ("C701341", "Espressif ESP32-WROOM-32E-N4"),
    ("L9637D", "Package_SO:SOIC-8_3.9x4.9mm_P1.27mm"): ("C153038", "ST E-L9637D013TR"),
    ("ADS1115", "Package_SO:VSSOP-10_3x3mm_P0.5mm"): ("C37593", "TI ADS1115IDGSR"),
    ("MAX3232", "Package_SO:SOIC-16_3.9x9.9mm_P1.27mm"): ("C15846", "Maxim MAX3232ESE+T"),
    ("K7803-1000R3", "Converter_DCDC:Converter_DCDC_TRACO_TSR-1_THT"): ("C5369647", "YLPTEC K7803-1000R3, 6-36 V in"),
    ("SMCJ24A", "Diode_SMD:D_SMC"): ("C19077604", "SMCJ24A, 1.5 kW unidirectional TVS"),
    ("SS34", "Diode_SMD:D_SMA"): ("C8678", "SS34, 3 A 40 V Schottky"),
    ("220uF 35V", "Capacitor_SMD:CP_Elec_8x10.5"): ("C2983323", "GVT1V227M0810CNVC"),
    ("100nF", C0805): ("C28233", "Samsung CL21B104KCFNNNE, 100 V"),
    ("1uF", C0805): ("C28323", "Samsung CL21B105KBFNNNE"),
    ("10uF", C1206): ("C13585", "Samsung CL31A106KBHNNNE"),
    ("10k", R0805): ("C17414", "UniOhm 0805W8F1002T5E"),
    ("1k", R0805): ("C17513", "UniOhm 0805W8F1001T5E"),
    ("10k 0.1%", R0805): ("C110775", "Yageo RT0805BRD0710KL, 0.1% thin film"),
    ("510 1W", "Resistor_SMD:R_2512_6332Metric"): ("C36171", "UniOhm 25121WJ0511T4E"),
    ("LED", "LED_SMD:LED_0805_2012Metric"): ("C2295", "KT-0805R red"),
    ("RESET", "Button_Switch_SMD:SW_Push_1P1T_XKB_TS-1187A"): ("C318884", "XKB TS-1187A-B-A-B"),
    ("BOOT", "Button_Switch_SMD:SW_Push_1P1T_XKB_TS-1187A"): ("C318884", "XKB TS-1187A-B-A-B"),
    ("PROG", "Connector_PinHeader_2.54mm:PinHeader_1x06_P2.54mm_Vertical"): ("C42419913", "PZ254V-11-06P"),
    ("PANEL", "Connector_PinHeader_2.54mm:PinHeader_1x04_P2.54mm_Vertical"): ("C2691448", "PZ254V-11-04P"),
}
for _v in ("+12V", "WB1", "WB2", "L", "K", "AiM"):
    LCSC[(_v, TERM)] = ("C474892", "Cixi Kefa KF350-3.5-2P screw terminal")


def term(value, a, b, note=""):
    return ("Connector:Screw_Terminal_01x02", value, TERM, {"1": a, "2": b}, note)


def r(value, a, b, fp=R0805, note=""):
    return ("Device:R", value, fp, {"1": a, "2": b}, note)


def c(value, a, b, fp=C0805, note=""):
    return ("Device:C", value, fp, {"1": a, "2": b}, note)


# ref: (symbol, value, footprint, {pin: net}, note)
PARTS = {
    # ---- power: switched 12 V in, reverse and surge protection, 3.3 V
    "J1": term("+12V", "VIN", "GND", "Switched +12 V, fused at the tap"),
    "D2": ("Device:D_TVS", "SMCJ24A", "Diode_SMD:D_SMC", {"1": "VIN", "2": "GND"}, "TVS, unidirectional"),
    "D1": ("Device:D_Schottky", "SS34", "Diode_SMD:D_SMA", {"1": "V12P", "2": "VIN"}, "reverse polarity"),
    "C1": ("Device:C_Polarized", "220uF 35V", "Capacitor_SMD:CP_Elec_8x10.5", {"1": "V12P", "2": "GND"}, ""),
    "C2": c("100nF", "V12P", "GND"),
    "U2": ("Converter_DCDC:TSR_1-2433", "K7803-1000R3", "Converter_DCDC:Converter_DCDC_TRACO_TSR-1_THT",
           {"1": "V12P", "2": "GND", "3": "+3V3"}, "TSR 1 pinout"),
    "C12": c("10uF", "+3V3", "GND", C1206),
    # ---- ESP32
    "U6": ("RF_Module:ESP32-WROOM-32E", "ESP32-WROOM-32E", "RF_Module:ESP32-WROOM-32E",
           {"1": "GND", "15": "GND", "38": "GND", "39": "GND", "2": "+3V3", "3": "EN",
            "25": "IO0", "27": "K_RX", "28": "K_TX", "33": "SDA", "36": "SCL",
            "10": "AIM_TX", "12": "LED", "34": "RXD0", "35": "TXD0"}, ""),
    "C9": c("10uF", "+3V3", "GND", C1206, "at module pin 2"),
    "C10": c("100nF", "+3V3", "GND", note="at module pin 2"),
    "R12": r("10k", "+3V3", "EN"),
    "C11": c("1uF", "EN", "GND"),
    "R13": r("10k", "+3V3", "IO0"),
    "SW1": ("Switch:SW_Push", "RESET", "Button_Switch_SMD:SW_Push_1P1T_XKB_TS-1187A", {"1": "EN", "2": "GND"}, ""),
    "SW2": ("Switch:SW_Push", "BOOT", "Button_Switch_SMD:SW_Push_1P1T_XKB_TS-1187A", {"1": "IO0", "2": "GND"}, ""),
    "J5": ("box:Prog_Header", "PROG", "Connector_PinHeader_2.54mm:PinHeader_1x06_P2.54mm_Vertical",
           {"1": "GND", "2": "TXD0", "3": "RXD0", "4": "EN", "5": "IO0", "6": "+3V3"}, "3.3 V USB-serial"),
    "R2": r("1k", "LED", "LED_A"),
    "D3": ("Device:LED", "LED", "LED_SMD:LED_0805_2012Metric", {"1": "GND", "2": "LED_A"}, ""),
    "R14": r("1k", "LED", "LED_EXT", note="panel LED"),
    "J6": ("box:Panel_Header", "PANEL", "Connector_PinHeader_2.54mm:PinHeader_1x04_P2.54mm_Vertical",
           {"1": "IO0", "2": "GND", "3": "LED_EXT", "4": "GND"}, "panel button and LED"),
    # ---- K and L drivers. Each driver and its pull-up reach the bike through a solder jumper,
    # so either line can be cut loose with a knife.
    "U1": ("box:L9637D", "L9637D", "Package_SO:SOIC-8_3.9x4.9mm_P1.27mm",
           {"1": "K_RX", "3": "+3V3", "4": "K_TX", "5": "GND", "6": "K_DRV", "7": "V12P"}, "K driver"),
    "C3": c("100nF", "V12P", "GND"),
    "C4": c("100nF", "+3V3", "GND"),
    "R1": r("510 1W", "V12P", "K_DRV", "Resistor_SMD:R_2512_6332Metric", "K pull-up"),
    "JP3": ("Jumper:SolderJumper_2_Bridged", "K", SJ_CLOSED, {"1": "K_DRV", "2": "KLINE"}, "cut to free K"),
    "U5": ("box:L9637D", "L9637D", "Package_SO:SOIC-8_3.9x4.9mm_P1.27mm",
           {"3": "+3V3", "4": "K_TX", "5": "GND", "6": "L_DRV", "7": "V12P"}, "L driver"),
    "C7": c("100nF", "V12P", "GND"),
    "C8": c("100nF", "+3V3", "GND"),
    "R3": r("510 1W", "V12P", "L_DRV", "Resistor_SMD:R_2512_6332Metric", "L pull-up"),
    "JP4": ("Jumper:SolderJumper_2_Bridged", "L", SJ_CLOSED, {"1": "L_DRV", "2": "LLINE"}, "cut to free L"),
    "J2": term("L", "LLINE", "GND", "bike plug pin 1 (blue) and 2 (ground)"),
    "J8": term("K", "KLINE", "GND", "bike plug pin 3 (white); spare ground"),
    "TP1": ("Connector:TestPoint", "K", TP, {"1": "KLINE"}, ""),
    "TP2": ("Connector:TestPoint", "L", TP, {"1": "LLINE"}, ""),
    "TP3": ("Connector:TestPoint", "TX", TP, {"1": "K_TX"}, ""),
    "TP4": ("Connector:TestPoint", "RX", TP, {"1": "K_RX"}, ""),
    "TP5": ("Connector:TestPoint", "3V3", TP, {"1": "+3V3"}, ""),
    "TP6": ("Connector:TestPoint", "12V", TP, {"1": "V12P"}, ""),
    "TP7": ("Connector:TestPoint", "GND", TP, {"1": "GND"}, ""),
    # ---- wideband: ADS1115, two differential pairs through matched halving dividers
    "U3": ("Analog_ADC:ADS1115IDGS", "ADS1115", "Package_SO:VSSOP-10_3x3mm_P0.5mm",
           {"1": "GND", "3": "GND", "4": "A0", "5": "A1", "6": "A2", "7": "A3", "8": "+3V3",
            "9": "SDA", "10": "SCL"}, "address 48h"),
    "C13": c("100nF", "+3V3", "GND"),
    "R15": r("10k", "+3V3", "SDA", note="I2C pull-up"),
    "R16": r("10k", "+3V3", "SCL", note="I2C pull-up"),
    "J3": term("WB1", "WB1", "WB1R", "wideband 1 signal and return"),
    "J9": term("WB2", "WB2", "WB2R", "wideband 2 signal and return"),
    "R4": r("10k 0.1%", "WB1", "A0"), "R5": r("10k 0.1%", "A0", "GND"),
    "R6": r("10k 0.1%", "WB1R", "A1"), "R7": r("10k 0.1%", "A1", "GND"),
    "R8": r("10k 0.1%", "WB2", "A2"), "R9": r("10k 0.1%", "A2", "GND"),
    "R10": r("10k 0.1%", "WB2R", "A3"), "R11": r("10k 0.1%", "A3", "GND"),
    "C5": c("100nF", "A0", "A1"),
    "C6": c("100nF", "A2", "A3"),
    "JP1": ("Jumper:SolderJumper_2_Open", "WB1 RET", SJ_OPEN, {"1": "WB1R", "2": "GND"}, "bridge if no separate return"),
    "JP2": ("Jumper:SolderJumper_2_Open", "WB2 RET", SJ_OPEN, {"1": "WB2R", "2": "GND"}, "bridge if no separate return"),
    # ---- AiM: MAX3232, first driver only
    "U4": ("Interface_UART:MAX3232", "MAX3232", "Package_SO:SOIC-16_3.9x9.9mm_P1.27mm",
           {"1": "C1P", "2": "VPOS", "3": "C1N", "4": "C2P", "5": "C2N", "6": "VNEG",
            "10": "GND", "11": "AIM_TX", "14": "AIM_232", "15": "GND", "16": "+3V3"}, ""),
    "C14": c("100nF", "C1P", "C1N"),
    "C15": c("100nF", "C2P", "C2N"),
    "C16": c("100nF", "VPOS", "GND"),
    "C17": c("100nF", "GND", "VNEG"),
    "C18": c("100nF", "+3V3", "GND"),
    "J4": term("AiM", "AIM_232", "GND", "AiM RS-232 in and ground"),
}

POWER_NETS = {"VIN", "V12P", "GND", "+3V3"}
