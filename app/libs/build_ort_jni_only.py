from argparse import ArgumentParser
from hashlib import file_digest
from io import BytesIO
from pathlib import Path
from struct import pack_into, unpack_from
from zipfile import ZipFile

from elftools.elf.elffile import ELFFile


BASE = Path(__file__).resolve().parent
CORE = 'libonnxruntime.so'
BINDING = 'libonnxruntime4j_jni.so'
ABIS = ('arm64-v8a', 'armeabi-v7a', 'x86', 'x86_64')
ORT_VERSION_OLD = 'VERS_1.28.0'
ORT_VERSION = 'VERS_1.28.2'
OFFICIAL_SHA256 = 'f351a0638696f54b35184290dbc001d66daae17281ad0b548d2c70347d53b8a9'
SHERPA_SHA256 = '4c766e2e74c9d33d595338c21fe3b305c73ba45d47e96a235675c33142a2ec50'
EXPECTED_IMPORTS = {'OrtGetApiBase', 'OrtSessionOptionsAppendExecutionProvider_CPU',
                    'OrtSessionOptionsAppendExecutionProvider_Nnapi'}


def gnu_elf_version_hash(name):
    value = 0
    for char in name.encode('ascii'):
        value = (value << 4) + char
        high = value & 0xf0000000
        value = (value ^ (high >> 24)) & ~high
    return value


def elf(data):
    return ELFFile(BytesIO(data))


def symbols(library, version_map):
    table = library.get_section_by_name('.dynsym')
    versions = library.get_section_by_name('.gnu.version')
    return {symbol.name: (symbol['st_shndx'], version_map.get(versions.get_symbol(i).entry.ndx))
            for i, symbol in enumerate(table.iter_symbols()) if symbol.name in EXPECTED_IMPORTS}


def imports(library):
    needs = library.get_section_by_name('.gnu.version_r')
    return {(entry.vna_other): (version.name, name.name, entry.vna_hash)
            for version, names in needs.iter_versions() for name in names for entry in [name.entry]}


def exports(library):
    needs = library.get_section_by_name('.gnu.version_d')
    return {version.entry.vd_ndx: (next(names).name, version.entry.vd_hash)
            for version, names in needs.iter_versions()}


def verify_linkage(binding, runtime, version):
    jni = elf(binding)
    core = elf(runtime)
    mapped_imports = symbols(jni, imports(jni))
    mapped_exports = symbols(core, exports(core))
    assert set(mapped_imports) == EXPECTED_IMPORTS == set(mapped_exports)
    assert jni.header.e_machine == core.header.e_machine
    assert list(jni.get_section_by_name('.dynamic').iter_tags('DT_NEEDED'))[0].needed == CORE
    assert next(core.get_section_by_name('.dynamic').iter_tags('DT_SONAME')).soname == CORE
    expected = (version, gnu_elf_version_hash(version))
    for name in EXPECTED_IMPORTS:
        assert mapped_imports[name] == ('SHN_UNDEF', (CORE, *expected)), mapped_imports[name]
        assert mapped_exports[name][0] != 'SHN_UNDEF' and mapped_exports[name][1] == expected, mapped_exports[name]


def retarget_version(binding):
    # The linker checks both the requirement's string and its ELF hash.
    result = bytearray(binding)
    jni = elf(binding)
    strings = jni.get_section_by_name('.dynstr')
    needs = jni.get_section_by_name('.gnu.version_r')
    order = '<' if jni.little_endian else '>'
    cursor = needs['sh_offset']
    changes = 0
    while True:
        _, count, needed, relative_aux, next_needed = unpack_from(order + 'HHIII', result, cursor)
        if strings.get_string(needed) == CORE:
            aux = cursor + relative_aux
            for _ in range(count):
                hash_value, _, _, name_offset, next_aux = unpack_from(order + 'IHHII', result, aux)
                if strings.get_string(name_offset) == ORT_VERSION_OLD:
                    assert hash_value == gnu_elf_version_hash(ORT_VERSION_OLD)
                    string_offset = strings['sh_offset'] + name_offset
                    current = ORT_VERSION.encode('ascii')
                    assert len(current) == len(ORT_VERSION_OLD)
                    result[string_offset:string_offset + len(current)] = current
                    pack_into(order + 'I', result, aux, gnu_elf_version_hash(ORT_VERSION))
                    changes += 1
                aux += next_aux
        if next_needed == 0:
            break
        cursor += next_needed
    assert changes == 1 and len(binding) == len(result)
    assert sum(before != after for before, after in zip(binding, result)) == 2
    return bytes(result)


def sha256(path):
    with path.open('rb') as source:
        return file_digest(source, 'sha256').hexdigest()


parser = ArgumentParser(description='Build the ONNX Runtime Java/JNI adapter against Sherpa 2.0.3.')
parser.add_argument('--official', type=Path, default=BASE / 'onnxruntime-android-1.28.0.aar')
parser.add_argument('--sherpa', type=Path, default=BASE.parent.parent / 'app' / 'libs' / 'sherpa-onnx-2.0.3.aar')
parser.add_argument('--output', type=Path, default=BASE / 'onnxruntime-android-1.28.0-sherpa-1.28.2.aar')
args = parser.parse_args()

assert sha256(args.official) == OFFICIAL_SHA256, 'Unexpected upstream ONNX Runtime AAR'
assert sha256(args.sherpa) == SHERPA_SHA256, 'Unexpected Sherpa AAR'

with ZipFile(args.official) as java, ZipFile(args.sherpa) as sherpa:
    modified = {}
    for abi in ABIS:
        core_path = f'jni/{abi}/{CORE}'
        jni_path = f'jni/{abi}/{BINDING}'
        original = java.read(jni_path)
        replacement = sherpa.read(core_path)
        verify_linkage(original, java.read(core_path), ORT_VERSION_OLD)
        patched = retarget_version(original)
        verify_linkage(patched, replacement, ORT_VERSION)
        modified[jni_path] = patched
        print(f'{abi}: {CORE} exports the three matching @{ORT_VERSION} JNI imports')

    with ZipFile(args.output, 'w') as output:
        for member in java.infolist():
            if not member.filename.endswith(f'/{CORE}'):
                data = modified.get(member.filename)
                output.writestr(member, java.read(member) if data is None else data)

with ZipFile(args.output) as output:
    assert not any(name.endswith(f'/{CORE}') for name in output.namelist())
    for name, expected in modified.items():
        assert output.read(name) == expected

for path in (args.official, args.sherpa, args.output):
    print(f'{path.name}: {path.stat().st_size} bytes; SHA-256 {sha256(path)}')
