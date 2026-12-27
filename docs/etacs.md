# ASX ETACS field notes

On 27 December 2026 a 2012 ASX returned the same 25 customisation bytes across two Diamond Controller sessions. The owner observed folding when locking with the key or remote. **The mirror field is still unknown.** Repeating a read establishes a stable baseline for this car. It cannot tell us which byte or bit controls the mirrors.

The goal is to stop automatic folding while retaining the cabin switch. The [workshop customisation table](https://www.jdmfsm.info/Auto/Japan/Mitsubishi/ASX/GA%20ASX%20RVR%20Outlander%20Sport%20%282011-2022%29/2012%20ASX%20GA%20Service%20Manual/SEARCH/2012/54/html/M154500250151600ENG.HTM) calls the setting **Auto fold mirror**. The [mirror checks](https://www.jdmfsm.info/Auto/Japan/Mitsubishi/ASX/GA%20ASX%20RVR%20Outlander%20Sport%20%282011-2022%29/2012%20ASX%20GA%20Service%20Manual/SEARCH/2012/51/html/M151102740179300ENG.HTM) list the available behaviours. Availability varies with equipment and market.

| Manual option | Behaviour to check |
| --- | --- |
| Not Auto | No automatic synchronisation. Verify the cabin switch separately. |
| Open Vehicle SPD | Unfold on reaching speed. |
| Open/Close by IG | Follow ignition. |
| OPN/CLS Keyles | Follow keyless locking and unlocking. Locking fits the observed behaviour. Unlocking remains unverified. |

The order of these labels gives no evidence for numeric values in a payload. The workshop table lists keyless operation as the initial setting for vehicles with electric retractable remote-controlled mirrors. This agrees with the observed lock behaviour. It cannot confirm what is currently programmed.

## Which setting to investigate

[MMC ELM Reader's compatibility rules](mmc-elm-reader.md) group both observed identifiers under `GEN2`. Diamond Controller still checks the exact identification records before requesting custom data. A family match alone would include other modules and software revisions.

A [Lancer X installation report](https://lancer-x.net/en/14-powerfold-mirrors-on-lancer-x.html) describes a retrofit using the same `8637A644` hardware. Its author describes mirror equipment and capabilities in **Variant** and selects **Not Auto** in **Custom** for button-only operation. Similar labels appear in both menus. This is a different vehicle, and the report does not establish a matching software suffix or diagnostic version.

The ASX already folds its mirrors electrically. Focus on the **Custom** preference and verify cabin-switch operation independently. There is no evidence here that the equipment configuration needs changing.

## What the vehicle returned

The evidence comes from owner-supplied app reports. These versions describe the builds used in the field. Check the [repository status](../README.md) for source availability.

| Build | Observation | Scope |
| --- | --- | --- |
| 0.4 | Bluetooth Classic adapter reported ELM327 v1.5, OBDII to RS232 Interpreter, AUTO ISO 15765-4 CAN 11/500 | An earlier connection banner displaced the first replies. Match each reply to its prompt before interpreting it. |
| 0.5 | Engine ECU `7E8` reported 0 rpm at ignition on, 846 rpm at idle, and 26 supported PIDs | Confirms engine communication only. |
| 0.6 | All 26 snapshot readings returned. Live data included adapter voltage and control module voltage (PID 42). Stored emissions code check reported none on `7E8`. | No codes were cleared. ETACS faults remain unchecked. |
| 0.7 | `1A87` and `1A9C` elicited identification replies on `504` | Candidate module identified. |
| 0.8.0 and 0.8.1 | Each session reported two identical custom data reads. The two displayed payloads also match across sessions. | Four reported reads, two visible payloads, one observed mirror behaviour. |

Supported Mode 01 PIDs from the engine ECU, in hexadecimal

```text
01 04 05 0B 0C 0D 0F 10 11 1C 1F 21 23 2C 2D 30 31 33 3C 42 45 49 4A 4C 4D 4E
```

## How to read the ETACS report

The adapter used 11-bit CAN at 500 kbit/s. The observed request ID was `620` and the response ID was `504`. These IDs are specific to this observation. The engine response ID `7E8` belongs to a separate exchange.

| Adapter settings acknowledged with OK | Role in this session |
| --- | --- |
| `ATSH620`, `ATCRA504` | Set the transmit header and filter received frames. |
| `ATCFC1` | Enable automatic CAN flow control. |
| `ATFCSH620`, `ATFCSD30000A`, `ATFCSM1` | Configure the flow-control header, data and mode for multi-frame responses. |

An adapter acknowledgment alone does not establish a module reply. The table below describes the reassembled diagnostic payloads shown by the app. It omits CAN transport framing.

| Request | Positive reply prefix | Reported content |
| --- | --- | --- |
| `1A 87` | `5A 87` | 22 bytes including prefix. ASCII part number `8637A644` followed by two spaces. |
| `1A 9C` | `5A 9C` | 21 bytes including prefix. ASCII software part `8637A644-B`. |
| `21 B2` | `61 B2` | 25 custom data bytes after the two-byte prefix. The app compared two reads in each session. |

Diamond Controller reported diagnostic version **19**. The profile for comparison is the combination of module, software and diagnostic version above. In the 0.8.0 copy, the next request `21B2` ran into the end of the `1A9C` line. The separate lines in 0.7 and 0.8.1 resolve the boundary. Do not append the request to the software part.

## Comparing saved files with a vehicle read

[MMCodingWriter 2.3](mmcodingwriter.md) supports an internal editor and separately saved files. A pair of independently labelled Custom (`.cuf`) files could narrow the search without connecting to a vehicle. Compare two saves of the same state first to identify changing file metadata. Then compare a copy with only the mirror option changed in an offline editor, if the editor supports the exact profile.

Keep file offsets and vehicle payload offsets separate. Locate the complete 25-byte baseline in an export or verify the file layout independently before translating any offset. A changed file byte could belong to metadata or an integrity field. The existing comparison page accepts English Diamond Controller reports only.

## Three different kinds of codes

- **Diagnostic requests** such as `21 B2` identify a read exchange.
- **[M.U.T.-III data items](https://www.jdmfsm.info/Auto/Japan/Mitsubishi/ASX/GA%20ASX%20RVR%20Outlander%20Sport%20%282011-2022%29/2012%20ASX%20GA%20Service%20Manual/SEARCH/2012/54/html/M154500130051600ENG.HTM)** 241 (Hold mirror open), 242 (Hold mirror close) and 267 (Mirror switch) are display references for signals. They provide no verified byte offsets or OBD PIDs.
- **[ETACS trouble codes](https://www.jdmfsm.info/Auto/Japan/Mitsubishi/ASX/GA%20ASX%20RVR%20Outlander%20Sport%20%282011-2022%29/2012%20ASX%20GA%20Service%20Manual/SEARCH/2012/54/html/M154500110132200ENG.HTM)** describe faults. Examples include B210A (+B supply low), B210B (+B supply high), B222C (coding incomplete), U0100 (engine CAN timeout) and U0231 (rain/light sensor LIN timeout). These are reference examples. None was established by the engine scan. The [historical planner](../planner/index.html) contains the 56-entry lookup.

## How to establish a mirror mapping

1. Keep the two original English reports privately. Record actual lock, unlock and cabin switch behaviour, module identifiers and the current option as independently read by a suitable service tool.
2. Seek a second labelled state on the same car and profile. If a qualified workshop changes only **Auto fold mirror** using the documented customisation menu, retain the original settings and follow the [coding precautions](https://www.jdmfsm.info/Auto/Japan/Mitsubishi/ASX/GA%20ASX%20RVR%20Outlander%20Sport%20%282011-2022%29/2012%20ASX%20GA%20Service%20Manual/SEARCH/2012/00/html/M100101500178100ENG.HTM). Record any other settings the workshop changed or reset.
3. Collect another pair of stable reads. Open [the comparison page](../tools/compare.html) from a local checkout with `etacs.js` beside it. Paste one complete report per side. The page checks the profile and reported match status. It cannot independently verify the second read hidden by the app or the vehicle identity.
4. The browser counts offsets from zero after `61 B2`. Android 0.8.1 numbers the same bytes from one. Each XOR mask marks changed bits, with bit 0 least significant. Verify a proposed mapping with a return to the original state and an independent repeat. If nothing changes, the setting may be elsewhere. If multiple fields change, preserve the ambiguity.

Keep reports, backups and identifiers out of Git. The tool has no vehicle connection or write function. No mirror offset, mask, checksum rule or write procedure has been established. See also [MMCodingWriter inspection](mmcodingwriter.md).
