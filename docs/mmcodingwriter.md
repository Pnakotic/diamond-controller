# MMCodingWriter 2.3 inspection

**Question** — Does this program expose a definition connecting the ASX **Auto fold mirror** option to the [25-byte ETACS read](etacs.md)?

No such definition has been verified. This note records the owner's Ghidra, ImHex and Linux terminal screenshots from 27 December 2026. The executable, archive, derived binaries and vehicle data are excluded. The build identifier in Windows version information is `0.0.2.3`. The filename was `MMCodingWriter_2.3.exe`.

## What the screenshots establish

- Ghidra 12.2 imported a little-endian 32-bit Windows PE for x86 at image base `0x00400000`. Its defined strings included `mscoree.dll` and `_CorExeMain`, evidence of a CLR startup path. The defined strings view lists recognised strings only.
- The entry at `0x00F26F14` jumps to `0x00F26F1E`. The displayed startup routine modifies bytes in memory before continuing. This code has no demonstrated connection to ETACS customisation.
- ImHex completed its Microsoft PE pattern with exit code 0. The Pattern Data pane showed six sections. Four had empty names. Section 4 has a much larger virtual size than file size.

| Index | Name | RVA (hex) | File offset (hex) | File bytes | Virtual bytes |
| --- | --- | ---: | ---: | ---: | ---: |
| 0 | unnamed | 002000 | 002000 | 540672 | 2048000 |
| 1 | unnamed | 1F6000 | 086000 | 0 | 73728 |
| 2 | unnamed | 208000 | 086000 | 512 | 8192 |
| 3 | .rsrc | 20A000 | 086200 | 73216 | 73728 |
| 4 | unnamed | 21C000 | 098000 | 1097216 | 7405568 |
| 5 | .data | 92C000 | 1A3E00 | 2091008 | 2097152 |

RVAs are relative to the image base. File offsets are relative to the start of the executable. Section 1 has no bytes on disk, which explains the repeated file offset. See the [Microsoft PE format reference](https://learn.microsoft.com/en-us/windows/win32/debug/pe-format#section-table-section-headers).

## Reproduce the string check

From the directory containing a locally obtained copy, the following Python 3 check only reads the file. It prints the first case-insensitive offset for each term and encoding. The owner's run printed only `Search complete.`

```sh
python3 - <<'PY'
from pathlib import Path

data = Path("MMCodingWriter_2.3.exe").read_bytes().lower()
terms = (
    "BSJB", "#Strings", "#US", "#Blob", "mscorlib", "System.Windows.Forms",
    "ETACS", "Mirror", "Folding", "Retract", "Customize", "Variant",
    "8637A644", "21B2",
)
for term in terms:
    for encoding in ("ascii", "utf-16-le"):
        offset = data.find(term.lower().encode(encoding))
        if offset >= 0:
            print(f"{term:24} {encoding:12} 0x{offset:08X}")
print("Search complete.")
PY
```

These observations are consistent with a packed application. They do not identify a packer, prove encryption or establish whether the application contains a mirror mapping. A search for the text `21B2` also misses binary bytes `21 B2`. A binary match alone would be insufficient evidence of a diagnostic request.

## Next evidence to collect

The Windows VM was still in planning at the time of this note. If testing a trusted copy, use an isolated disposable guest with a clean snapshot, networking disconnected, shared folders and clipboard disabled, and no vehicle or adapter attached. Record which offline menus, help pages and export formats are actually available. Look for an explicit module/software match and the exact mirror option labels. Distinguish an editor that understands individual settings from a tool that only transfers opaque configuration files.

A label in an unrelated profile cannot establish an offset on `8637A644-B`. Keep the second independently labelled vehicle state as the next validation step. No MMCodingWriter code or resources are required by Diamond Controller.
