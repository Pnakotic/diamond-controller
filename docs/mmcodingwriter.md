# MMCodingWriter 2.3 inspection

We have yet to verify a field definition connecting **Auto fold mirror** to the [25-byte ETACS read](etacs.md).

**MMCodingWriter 2.3 has a built-in editor.** The author's [release notes](https://forum.kolyandex.su/viewtopic.php?f=15&t=3) date its introduction to 11 August 2020 and list ETACS, engine and TC-SST support for models roughly through 2018. The [English instructions](https://forum.kolyandex.su/viewtopic.php?f=6&t=82) describe opening Editor after connecting to the car. They also document a separate workflow using saved files and MUT Coding Mitsubishi. Whether the built-in editor works offline for `8637A644-B` remains unverified.

## Which file matters

| Export | Purpose | Relevance to this ASX |
| --- | --- | --- |
| `.kon` | Variant coding | Equipment and capabilities. Preserve the original. |
| `.cuf` | Custom coding | Candidate source for comparing the **Auto fold mirror** preference. |

The author's [Russian instructions](https://forum.kolyandex.su/viewtopic.php?f=3&t=80) distinguish the Variant and Custom save operations. A [separate guide](https://ru.scribd.com/document/1033309342/%D0%98%D0%BD%D1%81%D1%82%D1%80%D1%83%D0%BA%D1%86%D0%B8%D1%8F-MMCodingWriter) identifies the Custom export as `.cuf`. No verified file layout connects a saved field to a particular byte of this car's `61 B2` reply.

## Static inspection on Linux

The owner supplied Ghidra, ImHex, Detect It Easy and terminal screenshots on 27 December 2026. The executable, archive, derived binaries and vehicle data are excluded. The build identifier in Windows version information is `0.0.2.3`. The filename was `MMCodingWriter_2.3.exe`.

Detect It Easy 4.0.0 initially returned **Unknown**. A later scan identified **Enigma** under Protector. Its heuristic results also flagged entry-point behaviour, repeated section names, compression, a .NET runtime attachment and imports resembling Enigma 3.70+. The exact protector version is unknown. The Visual C/C++ and linker guesses may refer to startup code. They cannot establish the language of the underlying editor.

The developer confirms that the distributed executable is packed and needs .NET Framework 4.0. A protector signature does not establish whether a particular download is safe to run.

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

The string search found no readable match in either encoding. Packing may explain that result. A search for the text `21B2` also misses binary bytes `21 B2`. Neither result identifies where the editor keeps its definitions.

## Next evidence to collect

No Windows VM session, connected editor test or matching Custom export was observed. The [MMC ELM Reader assets](mmc-elm-reader.md) offer an offline lead on Linux. For a candidate mapping, follow the [file comparison checks](etacs.md#comparing-saved-files-with-a-vehicle-read) and [vehicle validation plan](etacs.md#how-to-establish-a-mirror-mapping). Keep original files private.
