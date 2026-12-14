"""Parts and nets for the daughter box PCB. One list feeds both the schematic and the board.

Pin numbers are the footprint's pad numbers. L9637D pins checked against ST's data sheet:
1 RX, 2 LO, 3 VCC, 4 TX, 5 GND, 6 K, 7 VS, 8 LI.
"""

FP = "/usr/share/kicad/footprints"

# ref: (symbol, value, footprint, {pin: net}, note)
PARTS = {
    # ---- power
    "J1": ("box:Wire_Power", "12V in", "Connector_Wire:SolderWire-1sqmm_1x02_P5.4mm_D1.4mm_OD2.7mm",
           {"1": "VIN", "2": "GND"}, "Switched +12 V, fused at the tap"),
    "D2": ("Device:D_Zener", "1.5KE24A", "Diode_THT:D_DO-201AE_P15.24mm_Horizontal",
           {"1": "VIN", "2": "GND"}, "TVS, unidirectional"),
    "D1": ("Diode:1N5819", "1N5819", "Diode_THT:D_DO-41_SOD81_P10.16mm_Horizontal",
           {"1": "V12P", "2": "VIN"}, ""),
    "C1": ("Device:C_Polarized", "220uF 35V", "Capacitor_THT:CP_Radial_D8.0mm_P3.50mm",
           {"1": "V12P", "2": "GND"}, "lay flat"),
    "C2": ("Device:C", "100nF", "Capacitor_THT:C_Disc_D5.0mm_W2.5mm_P2.50mm", {"1": "V12P", "2": "GND"}, ""),
    "U2": ("Converter_DCDC:TSR_1-2433", "TSR 1-2433", "Converter_DCDC:Converter_DCDC_TRACO_TSR-1_THT",
           {"1": "V12P", "2": "GND", "3": "+3V3"}, ""),
    "C12": ("Device:C", "10uF", "Capacitor_SMD:C_1206_3216Metric", {"1": "+3V3", "2": "GND"}, ""),
    # ---- ESP32
    "U6": ("RF_Module:ESP32-WROOM-32E", "ESP32-WROOM-32E", "RF_Module:ESP32-WROOM-32E",
           {"1": "GND", "15": "GND", "38": "GND", "39": "GND", "2": "+3V3", "3": "EN",
            "25": "IO0", "27": "K_RX", "28": "K_TX", "33": "SDA", "36": "SCL",
            "10": "AIM_TX", "12": "LED", "34": "RXD0", "35": "TXD0"}, ""),
    "C9": ("Device:C", "10uF", "Capacitor_SMD:C_1206_3216Metric", {"1": "+3V3", "2": "GND"}, "at module pin 2"),
    "C10": ("Device:C", "100nF", "Capacitor_SMD:C_0805_2012Metric", {"1": "+3V3", "2": "GND"}, "at module pin 2"),
    "R12": ("Device:R", "10k", "Resistor_SMD:R_0805_2012Metric", {"1": "+3V3", "2": "EN"}, ""),
    "C11": ("Device:C", "1uF", "Capacitor_SMD:C_0805_2012Metric", {"1": "EN", "2": "GND"}, ""),
    "R13": ("Device:R", "10k", "Resistor_SMD:R_0805_2012Metric", {"1": "+3V3", "2": "IO0"}, ""),
    "SW1": ("Switch:SW_Push", "RESET", "Button_Switch_THT:SW_PUSH_6mm", {"1": "EN", "2": "GND"}, ""),
    "SW2": ("Switch:SW_Push", "BOOT", "Button_Switch_THT:SW_PUSH_6mm", {"1": "IO0", "2": "GND"}, ""),
    "J5": ("box:Prog_Header", "PROG", "Connector_PinHeader_2.54mm:PinHeader_1x06_P2.54mm_Vertical",
           {"1": "GND", "2": "TXD0", "3": "RXD0", "4": "EN", "5": "IO0", "6": "+3V3"}, "3.3 V USB-serial"),
    "R2": ("Device:R", "1k", "Resistor_SMD:R_0805_2012Metric", {"1": "LED", "2": "LED_A"}, ""),
    "D3": ("Device:LED", "LED", "LED_THT:LED_D3.0mm", {"1": "GND", "2": "LED_A"}, ""),
    # ---- K and L drivers
    "U1": ("box:L9637D", "L9637D", "Package_SO:SOIC-8_3.9x4.9mm_P1.27mm",
           {"1": "K_RX", "3": "+3V3", "4": "K_TX", "5": "GND", "6": "KLINE", "7": "V12P"}, "K driver"),
    "C3": ("Device:C", "100nF", "Capacitor_THT:C_Disc_D5.0mm_W2.5mm_P2.50mm", {"1": "V12P", "2": "GND"}, ""),
    "C4": ("Device:C", "100nF", "Capacitor_THT:C_Disc_D5.0mm_W2.5mm_P2.50mm", {"1": "+3V3", "2": "GND"}, ""),
    "R1": ("Device:R", "510 1W", "Resistor_THT:R_Axial_DIN0207_L6.3mm_D2.5mm_P10.16mm_Horizontal",
           {"1": "V12P", "2": "KLINE"}, "K pull-up"),
    "U5": ("box:L9637D", "L9637D", "Package_SO:SOIC-8_3.9x4.9mm_P1.27mm",
           {"3": "+3V3", "4": "K_TX", "5": "GND", "6": "LLINE", "7": "V12P"}, "L driver"),
    "C7": ("Device:C", "100nF", "Capacitor_THT:C_Disc_D5.0mm_W2.5mm_P2.50mm", {"1": "V12P", "2": "GND"}, ""),
    "C8": ("Device:C", "100nF", "Capacitor_THT:C_Disc_D5.0mm_W2.5mm_P2.50mm", {"1": "+3V3", "2": "GND"}, ""),
    "R3": ("Device:R", "510 1W", "Resistor_THT:R_Axial_DIN0207_L6.3mm_D2.5mm_P10.16mm_Horizontal",
           {"1": "V12P", "2": "LLINE"}, "L pull-up"),
    "J2": ("box:Wire_Bike", "To bike", "Connector_Wire:SolderWire-0.5sqmm_1x03_P4.8mm_D0.9mm_OD2.3mm",
           {"1": "LLINE", "2": "GND", "3": "KLINE"}, "Same order as the 3-pin plug"),
    # ---- wideband
    "U3": ("box:ADS1115_Board", "ADS1115 board", "Connector_PinHeader_2.54mm:PinHeader_1x10_P2.54mm_Vertical",
           {"1": "+3V3", "2": "GND", "3": "SCL", "4": "SDA", "5": "GND", "7": "A0", "8": "A1", "9": "A2", "10": "A3"},
           "Adafruit 1085 pin order"),
    "J3": ("box:Wire_Wideband", "Wideband", "Connector_Wire:SolderWire-0.5sqmm_1x04_P4.8mm_D0.9mm_OD2.3mm",
           {"1": "WB1", "2": "WB1R", "3": "WB2", "4": "WB2R"}, ""),
    "R4": ("Device:R", "10k 0.1%", "Resistor_THT:R_Axial_DIN0207_L6.3mm_D2.5mm_P2.54mm_Vertical", {"1": "WB1", "2": "A0"}, ""),
    "R5": ("Device:R", "10k 0.1%", "Resistor_THT:R_Axial_DIN0207_L6.3mm_D2.5mm_P2.54mm_Vertical", {"1": "A0", "2": "GND"}, ""),
    "R6": ("Device:R", "10k 0.1%", "Resistor_THT:R_Axial_DIN0207_L6.3mm_D2.5mm_P2.54mm_Vertical", {"1": "WB1R", "2": "A1"}, ""),
    "R7": ("Device:R", "10k 0.1%", "Resistor_THT:R_Axial_DIN0207_L6.3mm_D2.5mm_P2.54mm_Vertical", {"1": "A1", "2": "GND"}, ""),
    "R8": ("Device:R", "10k 0.1%", "Resistor_THT:R_Axial_DIN0207_L6.3mm_D2.5mm_P2.54mm_Vertical", {"1": "WB2", "2": "A2"}, ""),
    "R9": ("Device:R", "10k 0.1%", "Resistor_THT:R_Axial_DIN0207_L6.3mm_D2.5mm_P2.54mm_Vertical", {"1": "A2", "2": "GND"}, ""),
    "R10": ("Device:R", "10k 0.1%", "Resistor_THT:R_Axial_DIN0207_L6.3mm_D2.5mm_P2.54mm_Vertical", {"1": "WB2R", "2": "A3"}, ""),
    "R11": ("Device:R", "10k 0.1%", "Resistor_THT:R_Axial_DIN0207_L6.3mm_D2.5mm_P2.54mm_Vertical", {"1": "A3", "2": "GND"}, ""),
    "C5": ("Device:C", "100nF", "Capacitor_THT:C_Disc_D5.0mm_W2.5mm_P2.50mm", {"1": "A0", "2": "A1"}, ""),
    "C6": ("Device:C", "100nF", "Capacitor_THT:C_Disc_D5.0mm_W2.5mm_P2.50mm", {"1": "A2", "2": "A3"}, ""),
    "JP1": ("Jumper:Jumper_2_Open", "WB1 return to GND", "Connector_PinHeader_2.54mm:PinHeader_1x02_P2.54mm_Vertical",
            {"1": "WB1R", "2": "GND"}, ""),
    "JP2": ("Jumper:Jumper_2_Open", "WB2 return to GND", "Connector_PinHeader_2.54mm:PinHeader_1x02_P2.54mm_Vertical",
            {"1": "WB2R", "2": "GND"}, ""),
    # ---- AiM
    "U4": ("box:MAX3232_Board", "MAX3232 board", "Connector_PinHeader_2.54mm:PinHeader_1x10_P2.54mm_Vertical",
           {"1": "AIM_232", "5": "+3V3", "6": "GND", "7": "AIM_TX", "8": "GND"}, "SparkFun BOB-11189 pin order"),
    "J4": ("box:Wire_AiM", "AiM", "Connector_Wire:SolderWire-0.5sqmm_1x02_P4.8mm_D0.9mm_OD2.3mm",
           {"1": "AIM_232", "2": "GND"}, ""),
}

POWER_NETS = {"VIN", "V12P", "GND", "+3V3"}
