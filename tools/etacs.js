// Compare and decode exported Diamond Controller ETACS reports and .kon/.cuf backups locally. No vehicle transport.
'use strict';

const Etacs = (() => {
  // 8637A640-8637A647 ETACS family Custom coding (21 B2 -> 61 B2) field definitions (40 fields).
  const CUSTOM_FIELDS = [
    {byte: 0, mask: 0x0F, name: 'Turn power source', values: {0: 'ACC or IG1', 1: 'IG1', 15: 'Cannot select'}},
    {byte: 0, mask: 0xF0, name: 'Comfort flasher', values: {0: 'Disable', 1: 'Enable', 15: 'Cannot select'}},
    {byte: 1, mask: 0x0F, name: 'Hazard answer back', values: {0: 'Lock:1, Unlock:2', 1: 'Lock:1, Unlock:0', 2: 'Lock:0, Unlock:2', 3: 'Lock:2, Unlock:1', 4: 'Lock:0, Unlock:1', 5: 'Lock:2, Unlock:0', 6: 'Lock:0, Unlock:0', 15: 'Cannot select'}},
    {byte: 1, mask: 0xF0, name: 'Front wiper operation', values: {0: 'Normal INT', 1: 'Variable INT', 2: 'Speed Sensitive', 3: 'Rain Sensitive', 15: 'Cannot select'}},
    {byte: 2, mask: 0x0F, name: 'Front/rear wiper washer', values: {0: 'Only Washer', 1: 'Washer&Wiper', 2: 'With after wipe', 15: 'Cannot select'}},
    {byte: 2, mask: 0xF0, name: 'Intermittent time of rear wiper', values: {0: '0 sec', 1: '4 sec', 2: '8 sec', 3: '16 sec', 15: 'Cannot select'}},
    {byte: 3, mask: 0x0F, name: 'Rear wiper Low speed mode', values: {0: 'Disable', 1: 'Enable', 15: 'Cannot select'}},
    {byte: 3, mask: 0xF0, name: 'Auto fold mirror', values: {0: 'Not Auto', 1: 'Open Vehicle SPD', 2: 'Open/Close by IG', 3: 'OPN/CLS Keyless', 15: 'Cannot select'}},
    {byte: 4, mask: 0x0F, name: 'Sensitivity for auto lamp', values: {0: 'Level1 bright', 1: 'Level2 bright', 2: 'Level3', 3: 'Level4 dark', 4: 'Level5 dark', 15: 'Cannot select'}},
    {byte: 4, mask: 0xF0, name: 'Auto lamp linked wiper', values: {0: 'Disable', 1: 'Enable', 15: 'Cannot select'}},
    {byte: 5, mask: 0x0F, name: 'Room lamp delay timer with door', values: {0: '0 sec', 1: '7.5 sec', 2: '15 sec', 3: '30 sec', 4: '60 sec', 5: '120 sec', 6: '180 sec', 15: 'Cannot select'}},
    {byte: 5, mask: 0xF0, name: 'Head lamp auto cut customize', values: {0: 'Disable', 1: 'Enable (A-spec.)', 2: 'Enable (B-spec.)', 3: 'Enable (C-spec.)', 4: 'Enable (D-spec)', 5: 'Enable (E-spec)', 15: 'Cannot select'}},
    {byte: 6, mask: 0x0F, name: 'Interior lamp auto cut timer', values: {0: 'Disable', 1: '3min', 2: '30min', 3: '60min', 15: 'Cannot select'}},
    {byte: 6, mask: 0xF0, name: 'Auto door lock by vehicle speed', values: {0: 'Disable', 1: 'Relock', 2: 'Not relock', 15: 'Cannot select'}},
    {byte: 7, mask: 0xF0, name: 'Auto door unlock', values: {0: 'Disable', 1: 'Always(P pos)', 2: 'P/W unlock (P)', 3: 'Always(Lock pos)', 4: 'P/W unlock(Lock)', 15: 'Cannot select'}},
    {byte: 8, mask: 0x0F, name: 'Door unlock mode', values: {0: 'All Doors Unlock', 1: 'Dr door Unlock', 15: 'Cannot select'}},
    {byte: 8, mask: 0xF0, name: 'Power Door Unlock by Knob', values: {0: 'Enable', 1: 'Disable', 15: 'Cannot select'}},
    {byte: 9, mask: 0x0F, name: 'Deadlock Button Operation', values: {0: 'Twice', 1: 'Once', 15: 'Cannot select'}},
    {byte: 9, mask: 0xF0, name: 'Horn chirp by keyless', values: {0: 'Not sound horn', 1: 'Lock any time', 2: 'Lock/auto ON', 3: 'W lock any time', 15: 'Cannot select'}},
    {byte: 10, mask: 0x0F, name: 'Buzzer answer back', values: {0: 'Not sound buzzer', 1: 'At KOS', 2: 'At keyless', 3: 'At Both', 15: 'Cannot select'}},
    {byte: 10, mask: 0xF0, name: 'Timer lock timer', values: {0: '30 sec', 1: '60 sec', 2: '120 sec', 3: '180 sec', 15: 'Cannot select'}},
    {byte: 11, mask: 0x0F, name: 'Alarm', values: {0: 'Disable', 1: 'Enable', 15: 'Cannot select'}},
    {byte: 11, mask: 0xF0, name: 'Power window key off timer', values: {0: '0 sec', 1: '30 sec', 2: '180 sec', 3: '600 sec', 15: 'Cannot select'}},
    {byte: 12, mask: 0x0F, name: 'Duration of pre-alarm', values: {0: '10 sec', 1: '6 sec', 15: 'Cannot select'}},
    {byte: 12, mask: 0xF0, name: 'Multi mode', values: {0: 'Disable', 1: 'P/W:O&C, D/M:O&C', 2: 'P/W:O&C', 3: 'P/W:C, D/M:O&C', 4: 'D/M:O&C', 5: 'P/W:C', 15: 'Cannot select'}},
    {byte: 13, mask: 0x0F, name: 'Panic alarm switch', values: {0: 'Disable', 1: 'Enable', 15: 'Cannot select'}},
    {byte: 13, mask: 0xF0, name: 'Duration of horn chirp', values: {0: 'Short', 1: 'Long', 15: 'Cannot select'}},
    {byte: 14, mask: 0xF0, name: 'KOS key detect out from window', values: {0: 'Enable', 1: 'Disable', 15: 'Cannot select'}},
    {byte: 15, mask: 0x0F, name: 'KOS feature', values: {0: 'Both enable', 1: 'DoorEntry enable', 2: 'ENG start enable', 3: 'Both disable', 15: 'Cannot select'}},
    {byte: 15, mask: 0xF0, name: 'KOS unlock disable time', values: {0: '0 sec', 1: '3 sec', 2: '5 sec', 15: 'Cannot select'}},
    {byte: 16, mask: 0x0F, name: 'Remote ENG starter answer back', values: {0: 'Disable', 1: 'Enable', 15: 'Cannot select'}},
    {byte: 16, mask: 0xF0, name: 'P/W down operation after IG OFF', values: {0: 'Enable', 1: 'Disable', 15: 'Cannot select'}},
    {byte: 17, mask: 0x0F, name: 'P/W main SW during P/W locked', values: {0: 'Enable', 1: 'Disable', 15: 'Cannot select'}},
    {byte: 17, mask: 0xF0, name: 'ACC power auto cut', values: {0: 'Disable', 1: '30min', 2: '60min', 15: 'Cannot select'}},
    {byte: 18, mask: 0xF0, name: 'Comfort flasher switch time', values: {0: 'Normal', 1: 'Long', 15: 'Cannot select'}},
    {byte: 19, mask: 0xF0, name: 'Inteligent/Comfort washer custom', values: {0: 'Disable', 1: 'Enable', 15: 'Cannot select'}},
    {byte: 20, mask: 0x0F, name: 'Interior illumination control', values: {0: 'Same EXT lights', 1: 'Independe.Normal', 2: 'Independent late', 15: 'Cannot select'}},
    {byte: 20, mask: 0xF0, name: 'Coming home light', values: {0: 'Disable', 1: '15 sec', 2: '30 sec', 3: '60 sec', 4: '180 sec', 15: 'Cannot select'}},
    {byte: 21, mask: 0x0F, name: 'Welcome light', values: {0: 'Disable', 1: 'Small lamp', 2: 'Head lamp', 15: 'Cannot select'}},
    {byte: 22, mask: 0x0F, name: 'Rear wiper(linked reverse gear)', values: {0: 'Enable(R wip.ON)', 1: 'Enable(R/F wip.)', 15: 'Cannot select'}},
  ];

  // 8637A640-8637A647 ETACS family Variant coding (21 B0 -> 61 B0) field definitions (172 fields, synced with EtacsCatalog.java).
  const VARIANT_FIELDS = [
    {"byte":0,"mask":255,"name":"Vehicle line","values":{"128":"LANCER","129":"LANCER EVO","130":"-","131":"LANCER SPORTBACK","132":"OUTLANDER","133":"DELICA","134":"ASX/RVR/OUTLND S","160":"PEUG4007/CITROEN","192":"PAJERO","193":"PEUG4008/CITR C4"}},
    {"byte":1,"mask":127,"name":"Model year","values":{"12":"06","13":"06.5","14":"07","15":"07.5","16":"08","17":"08.5","18":"09","19":"09.5","20":"10","21":"10.5","22":"11","23":"11.5","24":"12","25":"12.5","26":"13","27":"13.5","28":"14","29":"14.5","30":"15","31":"15.5","32":"16","33":"16.5","34":"17","35":"17.5","36":"18","37":"18.5"}},
    {"byte":1,"mask":128,"name":"SST oil cooling fan","values":{"0":"Not present","1":"Present"}},
    {"byte":2,"mask":15,"name":"Destination","values":{"0":"JAPAN","1":"EXP","2":"U.S.","3":"EUR","4":"MMAL","5":"GCC"}},
    {"byte":2,"mask":240,"name":"Transmission","values":{"1":"5MT","2":"6MT","3":"CVT","4":"6AT","5":"TC-SST","6":"4AT"}},
    {"byte":3,"mask":255,"name":"Engine type","values":{"1":"3.0L S4 MIVEC","2":"BSY or BWC","3":"1.8L MPI D4/S4","4":"2.0L MPI D4/S4","5":"2.4L D4 MPI VVT","6":"1.5L D4 MPI VVT","7":"2.0L D4 VVT T/C","8":"2.2L DI I/C T/C","9":"1.8L DI-DC MIVEC","10":"2.2L DI-DC MIVEC","11":"1.6L D4 MPI VVT","12":"-","13":"1.6L DI I/C T/C","255":"-"}},
    {"byte":4,"mask":3,"name":"Engine power","values":{"0":"Normal","1":"Low power","2":"High power"}},
    {"byte":4,"mask":4,"name":"Handle side","values":{"0":"LHD","1":"RHD"}},
    {"byte":4,"mask":120,"name":"Chassis Type for A.S.C.","values":{"0":"Undefined","1":"Type 1","2":"Type 2","3":"Type 3","4":"Type 4","5":"Type 5","6":"Type 6","7":"Type 7","8":"Type 8","9":"Type 9","10":"Type 10","11":"Type 11","12":"Type 12","13":"Type 13","14":"Type 14","15":"Type 15"}},
    {"byte":4,"mask":128,"name":"OSS","values":{"0":"Not present","1":"Present"}},
    {"byte":5,"mask":7,"name":"Final drive","values":{"1":"Front Drive","2":"Rear Drive","3":"4WD FF Base","4":"4WD FR Base"}},
    {"byte":5,"mask":120,"name":"Transfer","values":{"1":"2WD","2":"ECC","3":"Center Diff+VCU","4":"ACD","5":"SS4-3"}},
    {"byte":5,"mask":128,"name":"IG off delay control","values":{"0":"Disable","1":"Enable"}},
    {"byte":6,"mask":48,"name":"Dead Lock Operation Customize","values":{"0":"Disable","1":"Enable","2":"Enable"}},
    {"byte":6,"mask":192,"name":"After wipe customize","values":{"0":"Disable","1":"Enable(def.D)","2":"Enable(def.E)"}},
    {"byte":7,"mask":0,"name":"Tire circumference","values":{"2015":"2015mm","2026":"2026mm","2066":"2066mm","2073":"2073mm","2082":"2082mm","2124":"2124mm","2155":"2155mm","2185":"2185mm"}},
    {"byte":9,"mask":255,"name":"Fuel tank","values":{"0":"Not used","19":"55L","21":"57L","22":"58L","23":"59L","24":"60L","26":"62L","27":"63L","30":"66L","34":"70L","255":"Initial value"}},
    {"byte":10,"mask":7,"name":"DRL type","values":{"0":"DRL not present","1":"Normal DRL","2":"Dimming DRL","4":"Independent DRL","5":"Dimming DRL w/ P","6":"IndependentDRL/P","7":"Normal DRL w/P"},"warning":"Dimming DRL options require a dedicated DRL dimming relay and ETACS dimmer circuit."},
    {"byte":10,"mask":24,"name":"Smart entry system","values":{"0":"Not present","1":"Type A","2":"Type B","3":"Type C"}},
    {"byte":10,"mask":32,"name":"TPMS","values":{"0":"Not present","1":"Present"}},
    {"byte":10,"mask":64,"name":"RKE Keyless entry","values":{"0":"Not present","1":"Present"}},
    {"byte":10,"mask":128,"name":"Airbag Auto Hazard","values":{"0":"Not present","1":"Present"}},
    {"byte":11,"mask":3,"name":"Immobilizer","values":{"0":"Not present","1":"Type A","2":"Type B"}},
    {"byte":11,"mask":8,"name":"Corner sensor","values":{"0":"Not present","1":"Present"}},
    {"byte":11,"mask":16,"name":"Head lamp auto leveling device","values":{"0":"Not present","1":"Present"},"warning":"Requires physical height sensors and auto-leveling unit."},
    {"byte":11,"mask":32,"name":"Oil level warning","values":{"0":"Not present","1":"Present"}},
    {"byte":11,"mask":64,"name":"Fuel filter warning","values":{"0":"Not present","1":"Present"}},
    {"byte":11,"mask":128,"name":"Speed meter scale","values":{"0":"Not used","1":"Not used"}},
    {"byte":12,"mask":1,"name":"Idle neutral control","values":{"0":"Not present","1":"Present"}},
    {"byte":12,"mask":2,"name":"Security alarm sensor","values":{"0":"Not present","1":"Present"}},
    {"byte":12,"mask":12,"name":"T/M oil cooler","values":{"0":"Not present","1":"Present(A)","2":"Present(B)","3":"Present(C)"}},
    {"byte":12,"mask":64,"name":"Side air bag","values":{"0":"Not present","1":"Present"}},
    {"byte":12,"mask":128,"name":"ACC power auto cut","values":{"0":"Default disabled","1":"Default enabled"}},
    {"byte":13,"mask":15,"name":"Number of speaker","values":{"0":"Premium original","1":"Speaker less","2":"2 speakers","3":"3 speakers","4":"4 speakers","5":"5 speakers","6":"6 speakers","7":"7 speakers","8":"8 speakers","9":"9 speakers","10":"10 speakers","11":"11 speakers","12":"12 speakers","13":"13 speakers","14":"14 speakers","15":"15 speakers"}},
    {"byte":13,"mask":16,"name":"Seat material","values":{"0":"Fabric/Leather","1":"Fabric/Leather"}},
    {"byte":13,"mask":224,"name":"Auto lamp control","values":{"0":"No/Chg Ok","1":"No/Chg Ng","2":"Lo ANLG/Chg Ok","3":"Lo RLS/Chg Ok","4":"Hi ANLG/Chg Ng","5":"Hi RLS/Chg Ng"},"warning":"RLS options require a windshield rain/light sensor."},
    {"byte":14,"mask":15,"name":"Front differential","values":{"1":"Open","2":"Helical","3":"ELSD"}},
    {"byte":14,"mask":240,"name":"Rear differential","values":{"0":"Undefined","1":"Open","2":"AYC","3":"LOM"}},
    {"byte":15,"mask":15,"name":"Power window type","values":{"0":"Not present","1":"Type P1","2":"Type P2","3":"Type P3","4":"Type P4","5":"Type P3 MMAL","6":"Type P4 MMAL"}},
    {"byte":15,"mask":240,"name":"Sun roof type","values":{"0":"Not present","1":"Type S1","2":"Type S2","3":"Type S3","4":"Type S4","5":"Type S3 MMAL"}},
    {"byte":16,"mask":1,"name":"WCM","values":{"0":"Not present","1":"Present"}},
    {"byte":16,"mask":2,"name":"OCM","values":{"0":"Not present","1":"Present"}},
    {"byte":16,"mask":4,"name":"ORC","values":{"0":"Not present","1":"Present"}},
    {"byte":16,"mask":8,"name":"A/C","values":{"0":"Not present","1":"Present"}},
    {"byte":16,"mask":16,"name":"AUDIO","values":{"0":"Not present","1":"Present"}},
    {"byte":16,"mask":32,"name":"AND","values":{"0":"Not present","1":"Present"}},
    {"byte":16,"mask":192,"name":"Siren answer","values":{"0":"Disable","1":"Enable(def.D)","2":"Enable(def.E)"}},
    {"byte":17,"mask":1,"name":"Security alarm siren","values":{"0":"Not present","1":"Present"}},
    {"byte":17,"mask":2,"name":"CAMERA","values":{"0":"Not present","1":"Present"}},
    {"byte":17,"mask":4,"name":"Corner sensor control unit","values":{"0":"Not present","1":"Present"}},
    {"byte":17,"mask":8,"name":"Electric Slide door (Left)","values":{"0":"Not present","1":"Present"}},
    {"byte":17,"mask":16,"name":"Electric Slide door (Right)","values":{"0":"Not present","1":"Present"}},
    {"byte":17,"mask":32,"name":"ETG","values":{"0":"Not present","1":"Present"}},
    {"byte":17,"mask":64,"name":"ESS ECU","values":{"0":"Not present","1":"Present"}},
    {"byte":17,"mask":128,"name":"HFM","values":{"0":"Not present","1":"Present"}},
    {"byte":18,"mask":3,"name":"Inteligent/Comfort washer custom","values":{"0":"Disable","1":"Enable(def.D)","2":"Enable(def.E)"}},
    {"byte":18,"mask":12,"name":"Head Lamp Leveling system type","values":{"0":"Type1/No present","1":"Type 2","2":"Type 3","3":"Type 4"}},
    {"byte":18,"mask":16,"name":"Rear wiper mode","values":{"0":"Without Lo cntl","1":"With Lo control"}},
    {"byte":18,"mask":32,"name":"KOS door entry type","values":{"0":"Sensor & Switch","1":"Switch"}},
    {"byte":18,"mask":192,"name":"Rear wiper by reverse customize","values":{"0":"Disable","1":"Enable(def.RR)","2":"Enable(d.FR/RR)"}},
    {"byte":19,"mask":1,"name":"ABS","values":{"0":"Not present","1":"Present"}},
    {"byte":19,"mask":2,"name":"A.S.C.","values":{"0":"Not present","1":"Present"}},
    {"byte":19,"mask":4,"name":"Auto fold mirror","values":{"0":"SPD/Not present","1":"Keyless/KOS"}},
    {"byte":19,"mask":8,"name":"SAS","values":{"0":"Not present","1":"Present"}},
    {"byte":19,"mask":16,"name":"4WD/AWC","values":{"0":"Not present","1":"Present"}},
    {"byte":19,"mask":32,"name":"TCM","values":{"0":"Not present","1":"Present"}},
    {"byte":19,"mask":64,"name":"ACTV_STB","values":{"0":"Not used","1":"Not used"}},
    {"byte":19,"mask":128,"name":"Door unlock by IG lock customize","values":{"0":"Disable","1":"Enable(def.D)"}},
    {"byte":20,"mask":1,"name":"Shift lock","values":{"0":"Not present","1":"Present"}},
    {"byte":20,"mask":2,"name":"EPS","values":{"0":"Not present","1":"Present"}},
    {"byte":20,"mask":4,"name":"ACDAYC","values":{"0":"Not present","1":"Present"}},
    {"byte":20,"mask":24,"name":"Coming home light customize","values":{"0":"Disable","1":"Enable(def.D)","2":"Enable(def.E)"}},
    {"byte":20,"mask":96,"name":"Welcome light customize","values":{"0":"Disable","1":"Enable(def.D)","2":"Enable(d.Small)","3":"Enable(d.Head)"}},
    {"byte":20,"mask":128,"name":"Indirect lamp","values":{"0":"Not present","1":"Present"}},
    {"byte":21,"mask":1,"name":"Power window Dr","values":{"0":"Not present","1":"Present"}},
    {"byte":21,"mask":2,"name":"Power window As","values":{"0":"Not present","1":"Present"}},
    {"byte":21,"mask":4,"name":"Power window RR","values":{"0":"Not present","1":"Present"}},
    {"byte":21,"mask":8,"name":"Power window RL","values":{"0":"Not present","1":"Present"}},
    {"byte":21,"mask":16,"name":"ESS by stop lamp","values":{"0":"Not present","1":"Present"},"warning":"GEN2 note: older ABS modules may not support ESS (check for U1417 after enabling)."},
    {"byte":21,"mask":32,"name":"Sun roof","values":{"0":"Not present","1":"Present"}},
    {"byte":21,"mask":64,"name":"RLS","values":{"0":"Not present","1":"Present"}},
    {"byte":22,"mask":3,"name":"IG key illumination","values":{"0":"Disable","1":"W/o getting off","2":"W/ getting off"}},
    {"byte":22,"mask":12,"name":"Turn signal bulb","values":{"0":"21W+21W+5W","1":"21W+16W+5W","2":"21/21/21/21/0.36","3":"21/16/21/16/0.36"}},
    {"byte":22,"mask":16,"name":"Rear wiper","values":{"0":"Disable","1":"Enable"}},
    {"byte":22,"mask":32,"name":"Fold mirror","values":{"0":"Disable","1":"Enable"}},
    {"byte":22,"mask":64,"name":"Head lamp","values":{"0":"2 beams","1":"4 beams"}},
    {"byte":22,"mask":128,"name":"KOS function customize by Disp.","values":{"0":"Enable","1":"Disable"}},
    {"byte":23,"mask":15,"name":"Head lamp washer","values":{"0":"Disable","1":"Popup 1","2":"Popup1 w/ washer","3":"Non popup 1","4":"Non popup1 w/wsh","5":"Popup2","6":"Popup2 w/ washer","7":"Non popup2","8":"Non popup2 w/wsh"}},
    {"byte":23,"mask":16,"name":"Front fog lamp mode","values":{"0":"A-spec.","1":"B-spec."}},
    {"byte":23,"mask":32,"name":"Front fog lamp","values":{"0":"Not present","1":"Present"}},
    {"byte":23,"mask":192,"name":"Rear fog lamp","values":{"0":"NotPresent/ChgOk","1":"Present/Chg Ok","2":"Present/Chg Ng"}},
    {"byte":24,"mask":1,"name":"Room lamp delay timer/door & H/L","values":{"0":"Short","1":"Long"}},
    {"byte":24,"mask":6,"name":"Room lamp by H/L","values":{"0":"Disable","1":"In dimming","2":"Full"}},
    {"byte":24,"mask":24,"name":"Gate/Trunk lamp","values":{"0":"Mode-1 (trunk)","1":"Mode-2 (cargo)","2":"Mode-3 (cabin)","3":"Mode4"}},
    {"byte":24,"mask":96,"name":"Head lamp auto cut mode","values":{"0":"E-spec.","1":"B-spec.","2":"C-spec.","3":"D-spec."}},
    {"byte":24,"mask":128,"name":"Head lamp auto cut","values":{"0":"Disable","1":"Enable"}},
    {"byte":25,"mask":7,"name":"Door lock system","values":{"0":"Not present","1":"A-spec(NAS)","2":"B-Spec/exceptUSH","3":"C-spec/exceptUSL","4":"D-spec/dead lock","5":"E-spec/exceptDLH"}},
    {"byte":25,"mask":24,"name":"Auto door lock/unlock","values":{"0":"Disable","1":"Crash unlock","2":"Crash + speed","3":"Speed lock"}},
    {"byte":25,"mask":96,"name":"Key reminder unlock","values":{"0":"Disable","1":"A-spec/Dr only","2":"B-spec/Dr and As"}},
    {"byte":25,"mask":128,"name":"Horn type","values":{"0":"Single horn","1":"Dual horn"}},
    {"byte":26,"mask":3,"name":"Gate/trunk opener mode","values":{"0":"Not present","1":"Present(Type 1)","2":"Present(Type 2)"}},
    {"byte":26,"mask":4,"name":"Cooling fan","values":{"0":"Relay control","1":"PWM control"}},
    {"byte":26,"mask":96,"name":"Security alarm function","values":{"0":"NotPresent/ChgOk","1":"NotPresent/ChgNg","2":"Present/Chg Ok","3":"Present/Chg Ng"}},
    {"byte":26,"mask":128,"name":"Pre-alarm","values":{"0":"Present","1":"Not present"}},
    {"byte":27,"mask":1,"name":"Multi mode RKE","values":{"0":"Disable","1":"Enable"}},
    {"byte":27,"mask":2,"name":"Gate/Trunk","values":{"0":"Gate type","1":"Trunk type"}},
    {"byte":27,"mask":12,"name":"Manner Switch","values":{"0":"NotPresent/ChgNg","1":"NotPresent/ChgOk","2":"Present/Chg Ok"}},
    {"byte":27,"mask":48,"name":"Remote engine starter","values":{"0":"NotPresent/ChgNg","1":"NotPresent/ChgOk","2":"Present/Chg Ok"},"warning":"Requires the physical factory remote engine starter module."},
    {"byte":27,"mask":64,"name":"Panic Alarm","values":{"0":"Disable","1":"Enable"}},
    {"byte":27,"mask":128,"name":"Right side view camera","values":{"0":"Not present","1":"Present"}},
    {"byte":28,"mask":3,"name":"Front wiper","values":{"0":"Normal INT","1":"Variable INT","2":"Speed Sensitive","3":"Rain Sensitive"},"warning":"Rain Sensitive mode requires a physical rain/light sensor."},
    {"byte":28,"mask":12,"name":"Comfort flasher type","values":{"0":"NotPresent/ChgNg","1":"NotPresent/ChgOk","2":"Present/Chg Ok"}},
    {"byte":28,"mask":16,"name":"Room lamp center switch","values":{"0":"Not present","1":"Present"}},
    {"byte":28,"mask":32,"name":"Wiper washer check valve","values":{"0":"Not present","1":"Present"}},
    {"byte":28,"mask":192,"name":"AUDIO/S.RADIO type","values":{"0":"PEUG4008/CITR C4","1":"AM MW/LW","2":"AM 1kHz step","3":"Other"}},
    {"byte":29,"mask":7,"name":"H/L leveling type","values":{"0":"Not present","1":"Com less/static","2":"Com less/dynamic","3":"CAN com/static","4":"CAN com/dynamic","7":"SNA"}},
    {"byte":29,"mask":56,"name":"AFS/ACL type","values":{"0":"Not present","1":"Swivel RHD type","2":"Swivel LHD type","3":"Fix bending lamp","4":"Cornering lamp"},"warning":"Requires AFS/ACL headlights and control module."},
    {"byte":29,"mask":64,"name":"ESS by turn lamp","values":{"0":"Not present","1":"Present"},"warning":"GEN2 note: older ABS modules may not support ESS (check for U1417 after enabling)."},
    {"byte":30,"mask":7,"name":"Compressor type","values":{"0":"No compressor","1":"Scroll 60cc","2":"Scroll 90cc"}},
    {"byte":30,"mask":8,"name":"Temperature type","values":{"0":"Celsius","1":"Fahrenheit"}},
    {"byte":30,"mask":16,"name":"Rear view camera","values":{"0":"Not present","1":"Present"}},
    {"byte":30,"mask":32,"name":"Nose view camera","values":{"0":"Not present","1":"Present"}},
    {"byte":30,"mask":64,"name":"Left side view camera","values":{"0":"Not present","1":"Present"}},
    {"byte":30,"mask":128,"name":"Average speed","values":{"0":"Not available","1":"Available"}},
    {"byte":31,"mask":15,"name":"Vehicle language status","values":{"0":"No request","1":"Japanese","2":"English","3":"French","4":"Spanish","5":"German","6":"Portuguese","7":"Dutch","8":"Italian","9":"Swedish","10":"Danish","11":"Russian","12":"Chinese","13":"Arabic"}},
    {"byte":31,"mask":48,"name":"Fuel amount","values":{"0":"Not used","1":"Not used","2":"Not used"}},
    {"byte":31,"mask":192,"name":"Fuel consumption scale","values":{"0":"km/L","1":"L/100km","2":"MPG (US)","3":"MPG (UK)"}},
    {"byte":32,"mask":1,"name":"Seat belt reminder logic","values":{"0":"EU","1":"Except EU"}},
    {"byte":32,"mask":2,"name":"Coolant temp gauge threshold","values":{"0":"Normal","1":"Hot"}},
    {"byte":32,"mask":28,"name":"Frost warning threshold","values":{"0":"Japan","1":"EUR","2":"U.S.","3":"Australia","4":"GCC","5":"EXP"}},
    {"byte":32,"mask":32,"name":"Distance to empty","values":{"0":"Not available","1":"Available"}},
    {"byte":32,"mask":64,"name":"Average fuel consumption","values":{"0":"Not available","1":"Available"}},
    {"byte":32,"mask":128,"name":"Instant fuel consumption","values":{"0":"Not available","1":"Available"}},
    {"byte":33,"mask":1,"name":"Time travelled","values":{"0":"Not available","1":"Available"}},
    {"byte":33,"mask":2,"name":"Distance travelled","values":{"0":"Not available","1":"Available"}},
    {"byte":33,"mask":4,"name":"Fuel used","values":{"0":"Not available","1":"Available"}},
    {"byte":33,"mask":8,"name":"Trip autoreset IG OFF","values":{"0":"Not available","1":"Available"}},
    {"byte":26,"mask":24,"name":"Security alarm mode","values":{"0":"Not present","1":"A-spec.","3":"C-spec."}},
    {"byte":33,"mask":16,"name":"Variable Speed Alarm","values":{"0":"Not available","1":"Available"},"warning":"Not supported by all early instrument cluster / ETACS revisions."},
    {"byte":33,"mask":32,"name":"Rest reminder","values":{"0":"Not available","1":"Available"}},
    {"byte":33,"mask":64,"name":"Instant speed","values":{"0":"Not available","1":"Available"}},
    {"byte":33,"mask":128,"name":"Seat belt reminder control type","values":{"0":"Non_AABT","1":"AABT"}},
    {"byte":34,"mask":1,"name":"Seat belt reminder flashing","values":{"0":"Not available","1":"Available"}},
    {"byte":34,"mask":6,"name":"Seat belt reminder indicator","values":{"0":"D&P independent","1":"D&P integrate","2":"Not available"}},
    {"byte":34,"mask":8,"name":"Reverse alarm","values":{"0":"Not available","1":"Available"}},
    {"byte":34,"mask":16,"name":"Key reminder","values":{"0":"Not available","1":"Available"}},
    {"byte":34,"mask":32,"name":"Lighting monitor","values":{"0":"Not available","1":"Available"}},
    {"byte":34,"mask":64,"name":"GCC speed alarm","values":{"0":"Not available","1":"Available"}},
    {"byte":34,"mask":128,"name":"Condition buzzer","values":{"0":"Not available","1":"Available"}},
    {"byte":35,"mask":1,"name":"Rent-a-car mode IG-OFF always","values":{"0":"Not available","1":"Available"}},
    {"byte":35,"mask":2,"name":"Fuel tank type","values":{"0":"Small","1":"Normal"}},
    {"byte":35,"mask":124,"name":"Service reminder schedule table","values":{"0":"Not available","1":"JPN 10","2":"JPN 11","3":"JPN 20","4":"JPN 30","5":"JPN 31","6":"JPN 40","7":"Reserved 1","8":"GCC/EXP 10","9":"AUS","10":"Reserved 2","11":"NAS 10","12":"NAS 11","13":"NAS 20","14":"NAS 21","15":"Reserved 3","16":"EU 10","17":"EU 11","18":"Optional","19":"EU 20","20":"GCC/EXP 20","31":"Function OFF"}},
    {"byte":36,"mask":15,"name":"TPMS information","values":{"0":"N/A","1":"190/260 kPa","2":"200/270 kPa","3":"210/280 kPa","4":"220kPa","5":"230kPa","6":"240kPa","7":"250kPa"}},
    {"byte":36,"mask":48,"name":"Horn chirp by keyless","values":{"0":"NotPresent/ChgNg","1":"NotPresent/ChgOk","2":"Present/Chg Ok"}},
    {"byte":36,"mask":64,"name":"Rear S/R Unlock Output","values":{"0":"Not present","1":"Present"}},
    {"byte":36,"mask":128,"name":"Trailer turn detection","values":{"0":"Not present","1":"Present"}},
    {"byte":37,"mask":1,"name":"Shift Lever","values":{"0":"Not present","1":"Present"}},
    {"byte":37,"mask":2,"name":"AFS/ACL/Leveling","values":{"0":"Not present","1":"Present"}},
    {"byte":37,"mask":4,"name":"Satellite Radio","values":{"0":"Not present","1":"Present"}},
    {"byte":37,"mask":8,"name":"Auto Stop & Go (AS&G)","values":{"0":"Not present","1":"Present"}},
    {"byte":37,"mask":112,"name":"Display opening type","values":{"0":"Not opening disp","1":"MMC","2":"OEM1","3":"OEM2","4":"Reserved"}},
    {"byte":37,"mask":128,"name":"GSI system","values":{"0":"Not present","1":"Present"}},
    {"byte":38,"mask":3,"name":"DRL function","values":{"0":"Present/Chg Ng","1":"NotPresent/ChgNg","2":"Present/Chg Ok","3":"NotPresent/ChgOk"}},
    {"byte":38,"mask":4,"name":"FACU","values":{"0":"Not present","1":"Present"}},
    {"byte":38,"mask":8,"name":"S-AWC Control display","values":{"0":"Not available","1":"Available"}},
    {"byte":38,"mask":16,"name":"Diesel particulate filter","values":{"0":"Not present","1":"Present"}},
    {"byte":38,"mask":32,"name":"Language mode","values":{"0":"Not available","1":"Available"}},
    {"byte":38,"mask":64,"name":"WSS","values":{"0":"Not present","1":"Present"}},
    {"byte":38,"mask":128,"name":"Door Unlock Mode Customize","values":{"0":"Disable","1":"Customize Enable"}},
    {"byte":39,"mask":7,"name":"RLS overwipe type","values":{"0":"Type 1","1":"Type 2","2":"Type 3","3":"Type 4","4":"Type 5","5":"Type 6","6":"Type 7","7":"Type 8"}},
    {"byte":39,"mask":24,"name":"RLS WS type","values":{"0":"Type 1 (Clear)","1":"Type 2 (Green)","2":"Type 3","3":"Type 4"}},
    {"byte":40,"mask":31,"name":"Security sensor gain setting","values":{"0":"Type 1","1":"Type 2","2":"Type 3","3":"Type 4","4":"Type 5","5":"Type 6","6":"Type 7","7":"Type 8","31":"SNA"}},
  ];

  const SUPPORTED_PARTS = new Set([
    '8637A640', '8637A641', '8637A642', '8637A643', '8637A644',
    '8637A645', '8637A646', '8637A647', '8637A914', '8637A915', '8637A920'
  ]);

  const MIN_VARIANT_BYTES = 40;
  const CODING_FILE_OFFSETS = {
    vin: 5,
    date: 83,
    part: 165,
    coding: 203,
    codingCopy: 715,
    crc: 1227,
  };

  function crc16(codingHex) {
    const padded = String(codingHex || '').toUpperCase().padEnd(512, ' ');
    let crc = 0xFFFF;
    for (let i = 0; i < padded.length; i++) {
      crc ^= padded.charCodeAt(i) & 0xFF;
      for (let bit = 0; bit < 8; bit++) {
        if ((crc & 1) !== 0) crc = ((crc >>> 1) ^ 0x8408) & 0xFFFF;
        else crc = (crc >>> 1) & 0xFFFF;
      }
    }
    return ((~crc) & 0xFFFF).toString(16).toUpperCase().padStart(4, '0');
  }

  function maskVin(vin) {
    const clean = String(vin || '').trim().toUpperCase();
    if (!clean) return '';
    if (clean.length <= 6) return '*'.repeat(clean.length);
    return clean.slice(0, clean.length - 6) + '******';
  }

  function toAsciiBytes(input) {
    if (input instanceof Uint8Array) return input;
    if (typeof Buffer !== 'undefined' && Buffer.isBuffer(input)) return new Uint8Array(input);
    const s = String(input || '');
    if (s.startsWith('\uFEFF')) {
      const out = new Uint8Array(s.length + 2);
      out[0] = 0xEF; out[1] = 0xBB; out[2] = 0xBF;
      for (let i = 1; i < s.length; i++) out[i + 2] = s.charCodeAt(i) & 0xFF;
      return out;
    }
    const out = new Uint8Array(s.length);
    for (let i = 0; i < s.length; i++) out[i] = s.charCodeAt(i) & 0xFF;
    return out;
  }

  function readToken(bytes, offset) {
    if (offset < 0 || offset >= bytes.length) return '';
    let s = '';
    for (let i = offset; i < bytes.length && s.length < 512; i++) {
      const ch = bytes[i];
      if (ch === 0x20 || ch === 0 || ch === 0x0D || ch === 0x0A) break;
      s += String.fromCharCode(ch);
    }
    return s.trim();
  }

  function readFixed(bytes, offset, maxLen) {
    if (offset < 0 || offset >= bytes.length) return '';
    const end = Math.min(bytes.length, offset + maxLen);
    let s = '';
    for (let i = offset; i < end; i++) {
      const ch = bytes[i];
      if (ch < 0x20 || ch > 0x7E) break;
      s += String.fromCharCode(ch);
    }
    return s.trim();
  }

  function decodeCodingFile(input, fileName) {
    const bytes = toAsciiBytes(input);
    const hasBom = bytes.length >= 3 && bytes[0] === 0xEF && bytes[1] === 0xBB && bytes[2] === 0xBF;
    const shift = hasBom ? 0 : -3;
    const crcPos = shift + CODING_FILE_OFFSETS.crc;
    if (bytes.length < crcPos) {
      throw new Error('Coding file is too short.');
    }
    if (bytes.length > shift + 1240) {
      throw new Error('Coding file is too long.');
    }
    for (let i = 0; i < crcPos; i++) {
      if (bytes[i] === 0x0A || bytes[i] === 0x0D) {
        throw new Error('Coding file cannot contain line breaks before CRC.');
      }
    }
    const vin = readToken(bytes, shift + CODING_FILE_OFFSETS.vin).toUpperCase();
    const part = readToken(bytes, shift + CODING_FILE_OFFSETS.part).toUpperCase();
    const timestamp = readFixed(bytes, shift + CODING_FILE_OFFSETS.date, 19);
    const primary = readToken(bytes, shift + CODING_FILE_OFFSETS.coding).toUpperCase();
    const secondary = readToken(bytes, shift + CODING_FILE_OFFSETS.codingCopy).toUpperCase();
    if (!/^[\da-f]{4,}$/i.test(primary) || primary.length % 2 !== 0) {
      throw new Error('Invalid coding hex payload inside backup file.');
    }
    const codingBytes = primary.match(/../g).map(pair => parseInt(pair, 16));
    const computedCrc = crc16(primary);
    const declaredCrc = crcPos + 4 <= bytes.length
      ? readFixed(bytes, crcPos, 4).toUpperCase()
      : '';
    const copiesMatch = primary === secondary;
    const crcValid = Boolean(declaredCrc) && declaredCrc === computedCrc;
    const lowerName = String(fileName || '').toLowerCase();
    const bank = lowerName.endsWith('.kon')
      ? 'VARIANT'
      : (lowerName.endsWith('.cuf') ? 'CUSTOM' : (codingBytes.length >= MIN_VARIANT_BYTES ? 'VARIANT' : 'CUSTOM'));
    return {
      sourceType: 'coding_file',
      fileName: fileName || '',
      bank,
      part,
      supportedPart: Boolean(part) && SUPPORTED_PARTS.has(part),
      vin,
      maskedVin: maskVin(vin),
      timestamp,
      bytes: codingBytes,
      hex: primary,
      copiesMatch,
      crcValid,
      crcState: crcValid ? 'OK' : 'MISMATCH',
      integrityStatus: (copiesMatch && crcValid) ? 'VERIFIED' : 'FAILED',
      integrityValid: copiesMatch && crcValid,
      integrityIssues: [
        ...(!copiesMatch ? ['Redundant copy disagrees with primary payload'] : []),
        ...(!crcValid ? ['CRC mismatch (declared ' + declaredCrc + ', computed ' + computedCrc + ')'] : []),
      ],
      declaredCrc,
      computedCrc,
    };
  }

  function looksLikeCodingFile(input) {
    try {
      decodeCodingFile(input);
      return true;
    } catch (e) {
      return false;
    }
  }

  function looksLikeRawHex(input) {
    const compact = String(input || '').replace(/\s+/g, '');
    return /^[\da-f]{16,512}$/i.test(compact) && compact.length % 2 === 0;
  }

  function parseReportStructured(report, fileName) {
    const text = String(report || '');
    const lines = text.replace(/\r\n?/g, '\n').split('\n').map(line => line.trim());
    function field(prefix, expected) {
      const matches = lines.filter(line => line.startsWith(prefix));
      if (matches.length !== 1 || !expected.test(matches[0])) {
        throw new Error('Missing, duplicate or unexpected field — ' + prefix);
      }
      return matches[0];
    }
    const statusOk = lines.some(line =>
      /^(Two matching reads\. No changes made\.|Variant and Custom reads verified\. No changes made\.|Partial ETACS coding read\. No changes made\.|Custom coding written and verified by read-back\.|Custom coding accepted \(7B B2\).*|Variant written.*ETACS rebooted.*|ETACS already has these (Custom|Variant) settings\. No write needed\.)$/.test(line)
    );
    if (!statusOk) {
      throw new Error('Missing, duplicate or unexpected field — verified read/write status');
    }
    field('Experimental', /^Experimental\s*·\s*620\s*→\s*504$/);
    const partLine = field('ETACS profile', /^ETACS profile matched\s*·\s*(8637[A-Z][0-9]{3})$/);
    const part = partLine.match(/(8637[A-Z][0-9]{3})$/)[1];
    if (!SUPPORTED_PARTS.has(part)) {
      throw new Error('Unsupported ETACS part — ' + part);
    }
    field('Diagnostic version', /^Diagnostic version\s*·\s*[0-9]{1,5}$/);
    field('Software part', /^Software part\s*·\s*(8637[A-Z][0-9]{3}(?:-[A-Z0-9]+)?|unavailable)$/);

    const bankHexLineIndices = new Set();

    function extractStrictBank(label, minLen, maxLen) {
      const indices = [];
      for (let i = 0; i < lines.length; i++) {
        if (new RegExp('^' + label + ' data\\b', 'i').test(lines[i])) indices.push(i);
      }
      if (indices.length === 0) return null;
      if (indices.length > 1) {
        throw new Error('Ambiguous duplicate ' + label + ' data block in report.');
      }
      const idx = indices[0];
      const hdrMatch = lines[idx].match(
        new RegExp('^' + label + ' data\\s*·\\s*([0-9]+)\\s*bytes(?:\\s*\\(CRC\\s+([0-9A-F]{4})\\))?$', 'i')
      );
      if (!hdrMatch) {
        throw new Error('Missing, duplicate or unexpected field — ' + label + ' data');
      }
      const declaredBytes = parseInt(hdrMatch[1], 10);
      if (declaredBytes < minLen || declaredBytes > maxLen) {
        throw new Error('Unexpected ' + label + ' byte length — ' + declaredBytes);
      }
      const declaredCrc = hdrMatch[2] ? hdrMatch[2].toUpperCase() : '';
      const hex = (lines[idx + 1] || '').toUpperCase();
      const hexPattern = new RegExp('^[\\da-f]{' + (declaredBytes * 2) + '}$', 'i');
      if (!hexPattern.test(hex)) {
        throw new Error('Expected a ' + declaredBytes + '-byte hex line immediately after ' + label + ' data.');
      }
      bankHexLineIndices.add(idx + 1);
      const bytes = hex.match(/../g).map(pair => parseInt(pair, 16));
      const computedCrc = crc16(hex);
      const crcState = !declaredCrc ? 'MISSING' : (declaredCrc === computedCrc ? 'OK' : 'MISMATCH');
      return {
        bytes,
        hex,
        declaredBytes,
        declaredCrc,
        computedCrc,
        crcState,
        crcValid: crcState === 'OK',
      };
    }

    const variantMeta = extractStrictBank('Variant', MIN_VARIANT_BYTES, 64);
    const customMeta = extractStrictBank('Custom', 8, 64);
    if (!variantMeta && !customMeta) {
      throw new Error('Missing, duplicate or unexpected field — Custom data or Variant data');
    }

    const strayHex = lines.some((line, idx) =>
      !bankHexLineIndices.has(idx) && /^[\da-f]{16,}$/i.test(line)
    );
    if (strayHex) {
      throw new Error('Unexpected extra raw hex line in report.');
    }

    const damagedMarker = /Integrity\s*·\s*FAILED|CRC unverified|damaged source/i.test(text);
    const primary = customMeta || variantMeta;
    const primaryBank = customMeta ? 'CUSTOM' : 'VARIANT';
    const bankEntries = [];
    if (variantMeta) bankEntries.push(['VARIANT', variantMeta]);
    if (customMeta) bankEntries.push(['CUSTOM', customMeta]);
    const issues = [];
    if (damagedMarker) issues.push('Report flagged failed integrity / damaged source');
    let anyMismatch = false;
    let anyMissing = false;
    for (const [bName, meta] of bankEntries) {
      if (meta.crcState === 'MISMATCH') {
        anyMismatch = true;
        issues.push(bName + ' CRC mismatch (declared ' + meta.declaredCrc + ', computed ' + meta.computedCrc + ')');
      } else if (meta.crcState === 'MISSING') {
        anyMissing = true;
        issues.push('Missing CRC (no declared CRC for ' + bName + ' data)');
      }
    }
    const integrityStatus = (damagedMarker || anyMismatch)
      ? 'FAILED'
      : (anyMissing ? 'UNVERIFIED' : 'VERIFIED');
    const overallCrcState = anyMismatch ? 'MISMATCH' : (anyMissing ? 'MISSING' : 'OK');

    return {
      sourceType: 'report',
      fileName: fileName || '',
      bank: primaryBank,
      part,
      supportedPart: SUPPORTED_PARTS.has(part),
      vin: '',
      maskedVin: '',
      timestamp: '',
      bytes: primary.bytes,
      hex: primary.hex,
      variantBytes: variantMeta ? variantMeta.bytes : null,
      customBytes: customMeta ? customMeta.bytes : null,
      variantMeta,
      customMeta,
      damagedMarker,
      copiesMatch: true,
      crcValid: overallCrcState === 'OK',
      crcState: overallCrcState,
      integrityStatus,
      integrityValid: integrityStatus === 'VERIFIED',
      integrityIssues: issues,
      declaredCrc: primary.declaredCrc,
      computedCrc: primary.computedCrc,
    };
  }

  function parse(report) {
    const parsed = parseReportStructured(report, '');
    if (!parsed.customBytes) {
      throw new Error('Missing, duplicate or unexpected field — Custom data');
    }
    return parsed.customBytes;
  }

  function parseInput(input, fileName) {
    if (input instanceof Uint8Array || (typeof Buffer !== 'undefined' && Buffer.isBuffer(input))) {
      if (looksLikeCodingFile(input)) return decodeCodingFile(input, fileName);
      const asText = typeof TextDecoder !== 'undefined'
        ? new TextDecoder('utf-8').decode(input)
        : Buffer.from(input).toString('utf8');
      return parseInput(asText, fileName);
    }
    const text = String(input || '');
    if (looksLikeCodingFile(text)) {
      return decodeCodingFile(text, fileName);
    }
    // Classify raw hex before report validation (#80), marking it explicitly unverified.
    if (looksLikeRawHex(text)) {
      const compact = text.replace(/\s+/g, '').toUpperCase();
      const bytes = compact.match(/../g).map(pair => parseInt(pair, 16));
      const bank = bytes.length >= MIN_VARIANT_BYTES ? 'VARIANT' : 'CUSTOM';
      return {
        sourceType: 'raw_hex',
        fileName: fileName || '',
        bank,
        part: '',
        supportedPart: false,
        vin: '',
        maskedVin: '',
        timestamp: '',
        bytes,
        hex: compact,
        copiesMatch: true,
        crcValid: false,
        crcState: 'MISSING',
        integrityStatus: 'UNVERIFIED',
        integrityValid: false,
        integrityIssues: ['Unverified raw hex input (missing CRC and ECU metadata)'],
        declaredCrc: '',
        computedCrc: crc16(compact),
      };
    }
    return parseReportStructured(text, fileName);
  }

  function integrityForBank(parsed, bank) {
    if (!parsed) {
      return {status: 'FAILED', issues: ['Missing input']};
    }
    if (parsed.sourceType === 'coding_file') {
      return {
        status: parsed.integrityStatus,
        issues: parsed.integrityIssues.slice(),
      };
    }
    if (parsed.sourceType === 'raw_hex') {
      return {
        status: 'UNVERIFIED',
        issues: ['Unverified raw hex input (missing CRC and ECU metadata)'],
      };
    }
    const meta = bank === 'VARIANT' ? parsed.variantMeta : parsed.customMeta;
    const issues = [];
    if (parsed.damagedMarker) issues.push('Report flagged failed integrity / damaged source');
    if (!meta) {
      issues.push(bank + ' data is absent from report');
      return {status: 'FAILED', issues};
    }
    if (meta.crcState === 'MISMATCH') {
      issues.push(bank + ' CRC mismatch (declared ' + meta.declaredCrc + ', computed ' + meta.computedCrc + ')');
    } else if (meta.crcState === 'MISSING') {
      issues.push('Missing CRC (no declared CRC for ' + bank + ' data)');
    }
    const status = (parsed.damagedMarker || meta.crcState === 'MISMATCH')
      ? 'FAILED'
      : (meta.crcState === 'MISSING' ? 'UNVERIFIED' : 'VERIFIED');
    return {status, issues};
  }

  function parseHexOrReport(input) {
    if (looksLikeRawHex(input)) {
      const compact = String(input || '').replace(/\s+/g, '');
      if (compact.length <= 128) {
        return compact.match(/../g).map(pair => parseInt(pair, 16));
      }
    }
    return parse(String(input || ''));
  }

  function trailingZeros(mask) {
    let shift = 0;
    let m = mask;
    while (m > 0 && (m & 1) === 0) {
      m >>>= 1;
      shift++;
    }
    return shift;
  }

  function readField(field, bytes) {
    let code;
    if (field.mask === 0) {
      code = ((bytes[field.byte] & 0xFF) << 8) | (bytes[field.byte + 1] & 0xFF);
    } else {
      const shift = trailingZeros(field.mask);
      code = (bytes[field.byte] & field.mask) >>> shift;
    }
    const label = Object.prototype.hasOwnProperty.call(field.values, code)
      ? field.values[code]
      : (field.mask === 0
        ? code + ' mm'
        : 'Unknown (0x' + code.toString(16).toUpperCase().padStart(2, '0') + ')');
    return {
      byte: field.byte,
      mask: field.mask,
      name: field.name,
      code,
      label,
      warning: field.warning || '',
    };
  }

  function decodeBank(bank, bytes) {
    const fields = bank === 'VARIANT' ? VARIANT_FIELDS : CUSTOM_FIELDS;
    return fields
      .filter(f => (f.mask === 0 ? f.byte + 1 < bytes.length : f.byte < bytes.length))
      .map(f => readField(f, bytes));
  }

  function decodeCustom(bytesOrReport) {
    const bytes = Array.isArray(bytesOrReport) ? bytesOrReport : parseHexOrReport(bytesOrReport);
    return decodeBank('CUSTOM', bytes);
  }

  function decodeVariant(bytesOrInput) {
    if (Array.isArray(bytesOrInput)) return decodeBank('VARIANT', bytesOrInput);
    const parsed = parseInput(bytesOrInput);
    const bytes = parsed.variantBytes || (parsed.bank === 'VARIANT' ? parsed.bytes : null);
    if (!bytes) throw new Error('No Variant coding payload found.');
    return decodeBank('VARIANT', bytes);
  }

  function compareBytes(a, b) {
    if (a.length !== b.length) {
      throw new Error('Payload lengths differ (' + a.length + ' vs ' + b.length + ' bytes).');
    }
    const hex = n => n.toString(16).toUpperCase().padStart(2, '0');
    const changes = [];
    a.forEach((value, offset) => {
      const mask = value ^ b[offset];
      if (!mask) return;
      const bits = [];
      for (let bit = 0; bit < 8; bit++) {
        if (mask & (1 << bit)) bits.push(bit);
      }
      changes.push({offset, before: hex(value), after: hex(b[offset]), xor: hex(mask), bits});
    });
    return changes;
  }

  function compare(before, after) {
    const a = parse(before);
    const b = parse(after);
    if (a.length !== b.length) {
      throw new Error('Custom payload lengths differ (' + a.length + ' vs ' + b.length + ' bytes).');
    }
    return compareBytes(a, b);
  }

  function compareBank(bank, bytesA, bytesB) {
    const rawChanges = compareBytes(bytesA, bytesB);
    const decA = decodeBank(bank, bytesA);
    const decB = decodeBank(bank, bytesB);
    const decodedChanges = [];
    for (let i = 0; i < decA.length && i < decB.length; i++) {
      if (decA[i].code !== decB[i].code) {
        decodedChanges.push({
          byte: decA[i].byte,
          mask: decA[i].mask,
          name: decA[i].name,
          beforeCode: decA[i].code,
          afterCode: decB[i].code,
          beforeLabel: decA[i].label,
          afterLabel: decB[i].label,
          warning: decB[i].warning || decA[i].warning || '',
        });
      }
    }
    return {bank, byteCount: bytesA.length, rawChanges, decodedChanges};
  }

  function compareDecoded(before, after) {
    const bytesA = Array.isArray(before) ? before : parseHexOrReport(before);
    const bytesB = Array.isArray(after) ? after : parseHexOrReport(after);
    if (bytesA.length !== bytesB.length) {
      throw new Error('Custom payload lengths differ (' + bytesA.length + ' vs ' + bytesB.length + ' bytes).');
    }
    const a = decodeBank('CUSTOM', bytesA);
    const b = decodeBank('CUSTOM', bytesB);
    const diffs = [];
    for (let i = 0; i < a.length; i++) {
      if (a[i].code !== b[i].code) {
        diffs.push({
          byte: a[i].byte,
          mask: a[i].mask,
          name: a[i].name,
          beforeCode: a[i].code,
          afterCode: b[i].code,
          beforeLabel: a[i].label,
          afterLabel: b[i].label,
        });
      }
    }
    return diffs;
  }

  return {
    CUSTOM_FIELDS,
    VARIANT_FIELDS,
    SUPPORTED_PARTS,
    crc16,
    maskVin,
    looksLikeCodingFile,
    looksLikeRawHex,
    decodeCodingFile,
    parseInput,
    integrityForBank,
    parse,
    parseHexOrReport,
    decodeBank,
    decodeCustom,
    decodeVariant,
    compare,
    compareBank,
    compareDecoded,
  };
})();

if (typeof module !== 'undefined') module.exports = Etacs;
