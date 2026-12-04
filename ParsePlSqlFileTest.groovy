import java.nio.file.Files

// 1. Jenkins @NonCPS 어노테이션 스텁을 메모리에 로드 (원본 ParsePlSqlFile.groovy 무수정 테스트)
GroovyClassLoader gcl = new GroovyClassLoader(this.class.classLoader)
gcl.parseClass('''
package com.cloudbees.groovy.cps
import java.lang.annotation.Retention
import java.lang.annotation.RetentionPolicy

@Retention(RetentionPolicy.RUNTIME)
@interface NonCPS {}
''')

File scriptFile = new File('ParsePlSqlFile.groovy')
assert scriptFile.exists() : "ParsePlSqlFile.groovy not found at ${scriptFile.absolutePath}"

Script parser = (Script) gcl.parseClass(scriptFile).newInstance()
// Jenkins readFile / fileExists Step 모킹 (ISO-8859-1 등 지정 인코딩으로 로컬 파일 읽기)
parser.metaClass.readFile = { Map args ->
    String enc = args.encoding ?: 'UTF-8'
    return new File(args.file as String).getText(enc)
}
parser.metaClass.fileExists = { String path ->
    return new File(path).exists()
}
// 파일 끝 'return this' 실행 확인
def loaded = parser.run()
assert loaded.is(parser) : 'Script should return this for Jenkins load compatibility'

File tempDir = Files.createTempDirectory('plsql-parser-test').toFile()
int passed = 0
int failed = 0

def runCase = { String name, Closure testBody ->
    try {
        testBody.call()
        println "[PASS] ${name}"
        passed++
    } catch (Throwable t) {
        println "[FAIL] ${name} -> ${t.message}"
        failed++
    }
}

def writeBytesAndExtract = { String fileName, byte[] bytes ->
    File f = new File(tempDir, fileName)
    f.bytes = bytes
    return parser.extractPlSqlObjectName(f.absolutePath)
}

def concatBytes = { byte[] a, byte[] b ->
    byte[] res = new byte[a.length + b.length]
    System.arraycopy(a, 0, res, 0, a.length)
    System.arraycopy(b, 0, res, a.length, b.length)
    return res
}

try {
    // --- 기본 DDL 패턴 ---
    runCase('기본 PACKAGE 선언 (대문자 변환)') {
        String sql = 'CREATE OR REPLACE PACKAGE pkg_order AS\nEND pkg_order;\n'
        assert writeBytesAndExtract('01.sql', sql.getBytes('UTF-8')) == 'PKG_ORDER'
    }

    runCase('PACKAGE BODY + 스키마명 제외') {
        String sql = 'CREATE OR REPLACE PACKAGE BODY hr.pkg_order IS\nEND;\n'
        assert writeBytesAndExtract('02.sql', sql.getBytes('UTF-8')) == 'PKG_ORDER'
    }

    runCase('EDITIONABLE FUNCTION + 큰따옴표 대소문자 유지') {
        String sql = 'create or replace editionable function "SCOTT"."Fn_Calc_Tax"(p_amt NUMBER) return number is begin return p_amt; end;'
        assert writeBytesAndExtract('03.sql', sql.getBytes('UTF-8')) == 'Fn_Calc_Tax'
    }

    runCase('NONEDITIONABLE + 줄바꿈 + 점 앞뒤 공백 + 특수문자($, #)') {
        String sql = 'CREATE NONEDITIONABLE PACKAGE\n  BODY\n  "MySchema" . pkg$test#1\nAS\nEND;'
        assert writeBytesAndExtract('04.sql', sql.getBytes('UTF-8')) == 'PKG$TEST#1'
    }

    // --- 공백 없는 큰따옴표 식별자 ---
    runCase('공백 없는 PACKAGE"NoSpace_Pkg"') {
        String sql = 'CREATE OR REPLACE PACKAGE"NoSpace_Pkg" AS END;'
        assert writeBytesAndExtract('05.sql', sql.getBytes('UTF-8')) == 'NoSpace_Pkg'
    }

    runCase('공백 없는 PACKAGE BODY"HR"."NoSpace_Body"') {
        String sql = 'CREATE OR REPLACE PACKAGE BODY"HR"."NoSpace_Body" IS END;'
        assert writeBytesAndExtract('06.sql', sql.getBytes('UTF-8')) == 'NoSpace_Body'
    }

    runCase('공백 없는 FUNCTION"NoSpace_Fn"') {
        String sql = 'CREATE OR REPLACE FUNCTION"NoSpace_Fn"(x NUMBER) RETURN NUMBER IS BEGIN RETURN x; END;'
        assert writeBytesAndExtract('07.sql', sql.getBytes('UTF-8')) == 'NoSpace_Fn'
    }

    // --- BODY 관련 엣지 케이스 ---
    runCase('패키지 이름이 BODY_UTIL인 경우') {
        String sql = 'CREATE OR REPLACE PACKAGE body_util AS END;'
        assert writeBytesAndExtract('08.sql', sql.getBytes('UTF-8')) == 'BODY_UTIL'
    }

    runCase('패키지 이름이 BODY인 경우 (AS / WRAPPED)') {
        assert writeBytesAndExtract('09a.sql', 'CREATE OR REPLACE PACKAGE body AS END;'.getBytes('UTF-8')) == 'BODY'
        assert writeBytesAndExtract('09b.sql', 'CREATE OR REPLACE PACKAGE body WRAPPED\na000000'.getBytes('UTF-8')) == 'BODY'
    }

    runCase('스키마 이름이 BODY인 PACKAGE 스펙') {
        String sql = 'CREATE OR REPLACE PACKAGE body.my_pkg AS END;'
        assert writeBytesAndExtract('10.sql', sql.getBytes('UTF-8')) == 'MY_PKG'
    }

    // --- 혼합 줄바꿈 (CRLF + CR + LF) ---
    runCase('CRLF / CR / LF 혼합 줄바꿈 + 단독 CR 뒤 한 줄 주석') {
        String sql = '-- header1\r\n-- header2 /* unclosed\rCREATE OR REPLACE PACKAGE pkg_mixed_eol\r\nAS\nEND;'
        assert writeBytesAndExtract('11.sql', sql.getBytes('UTF-8')) == 'PKG_MIXED_EOL'
    }

    // --- 복잡한 주석 / SQL*Plus 지시어 / 리터럴 / Q-quote ---
    runCase('복합 주석 + REM/PROMPT/SPOOL/DEFINE + 문자열/Q-quote 가짜 CREATE 무시') {
        String sql = '''/*
 * CREATE OR REPLACE PACKAGE fake_block_comment AS
 * -- nested dash
 */
-- single line /* unclosed block comment: CREATE OR REPLACE FUNCTION fake_line_comment
REM Don't touch CREATE OR REPLACE PACKAGE fake_rem
PROMPT User's script: CREATE OR REPLACE FUNCTION fake_prompt
SPOOL C:\\User's\\deploy.log
DEFINE title = "unclosed double quote
SELECT 'CREATE OR REPLACE PACKAGE fake_literal' FROM DUAL;
SELECT q'[Don't match CREATE OR REPLACE PACKAGE fake_qquote]' FROM DUAL;
CREATE/*c1*/OR/*c2*/REPLACE/*c3*/PACKAGE/*c4*/real_pkg AS
END real_pkg;
'''
        assert writeBytesAndExtract('12.sql', sql.getBytes('UTF-8')) == 'REAL_PKG'
    }

    // --- 다양한 인코딩 자동 판별 ---
    runCase('UTF-8 (BOM 없음) + 한글 주석') {
        String sql = '-- 한글 주석 테스트\nCREATE OR REPLACE PACKAGE pkg_utf8 AS END;'
        assert writeBytesAndExtract('13.sql', sql.getBytes('UTF-8')) == 'PKG_UTF8'
    }

    runCase('UTF-8 with BOM + 큰따옴표 한글 오브젝트명') {
        byte[] bom = [0xEF, 0xBB, 0xBF] as byte[]
        byte[] body = '-- 한글 BOM 테스트\r\nCREATE OR REPLACE PACKAGE "주문_패키지" AS END;'.getBytes('UTF-8')
        assert writeBytesAndExtract('14.sql', concatBytes(bom, body)) == '주문_패키지'
    }

    runCase('MS949 (확장완성형 한글 주석 + 큰따옴표 한글 함수명)') {
        String sql = '/* 확장완성형 테스트: 믜 쀍 한글 주석 */\r\nCREATE OR REPLACE FUNCTION "한글_함수"(p NUMBER) RETURN NUMBER IS BEGIN RETURN 1; END;'
        assert writeBytesAndExtract('15.sql', sql.getBytes('MS949')) == '한글_함수'
    }

    runCase('EUC-KR (한글 주석 + 영문 함수명)') {
        String sql = '-- 오라클 레거시 EUC-KR 파일\rCREATE OR REPLACE FUNCTION fn_euc_kr RETURN NUMBER IS BEGIN RETURN 1; END;'
        assert writeBytesAndExtract('16.sql', sql.getBytes('EUC-KR')) == 'FN_EUC_KR'
    }

    runCase('UTF-16LE with BOM') {
        byte[] bom = [0xFF, 0xFE] as byte[]
        byte[] body = '-- UTF-16LE BOM 테스트\r\nCREATE OR REPLACE PACKAGE pkg_utf16le_bom AS END;'.getBytes('UTF-16LE')
        assert writeBytesAndExtract('17.sql', concatBytes(bom, body)) == 'PKG_UTF16LE_BOM'
    }

    runCase('UTF-16BE with BOM') {
        byte[] bom = [0xFE, 0xFF] as byte[]
        byte[] body = '-- UTF-16BE BOM 테스트\nCREATE OR REPLACE PACKAGE pkg_utf16be_bom AS END;'.getBytes('UTF-16BE')
        assert writeBytesAndExtract('18.sql', concatBytes(bom, body)) == 'PKG_UTF16BE_BOM'
    }

    runCase('UTF-16LE without BOM (한글 "가" 다량 포함 주석)') {
        String koreanHeader = '/* ' + ('가나다라마바사아자차카타파하 ' * 40) + '*/\r\n'
        String sql = koreanHeader + 'CREATE OR REPLACE PACKAGE pkg_utf16le_nobom AS END;'
        assert writeBytesAndExtract('19.sql', sql.getBytes('UTF-16LE')) == 'PKG_UTF16LE_NOBOM'
    }

    runCase('UTF-16BE without BOM (한글 "가" 다량 포함 주석)') {
        String koreanHeader = '/* ' + ('가나다라마바사아자차카타파하 ' * 40) + '*/\n'
        String sql = koreanHeader + 'CREATE OR REPLACE FUNCTION fn_utf16be_nobom RETURN NUMBER IS BEGIN RETURN 0; END;'
        assert writeBytesAndExtract('20.sql', sql.getBytes('UTF-16BE')) == 'FN_UTF16BE_NOBOM'
    }

    runCase('UTF-32BE / UTF-32LE with BOM') {
        byte[] bomBE = [0x00, 0x00, 0xFE, 0xFF] as byte[]
        byte[] bodyBE = 'CREATE OR REPLACE PACKAGE pkg_utf32be AS END;'.getBytes('UTF-32BE')
        assert writeBytesAndExtract('21a.sql', concatBytes(bomBE, bodyBE)) == 'PKG_UTF32BE'

        byte[] bomLE = [0xFF, 0xFE, 0x00, 0x00] as byte[]
        byte[] bodyLE = 'CREATE OR REPLACE PACKAGE pkg_utf32le AS END;'.getBytes('UTF-32LE')
        assert writeBytesAndExtract('21b.sql', concatBytes(bomLE, bodyLE)) == 'PKG_UTF32LE'
    }

    // --- 미매칭 / 예외 케이스 ---
    runCase('비대상 객체(TABLE, PROCEDURE) 및 빈 파일/주석 전용 파일 -> null') {
        assert writeBytesAndExtract('22a.sql', 'CREATE TABLE my_table (id NUMBER);'.getBytes('UTF-8')) == null
        assert writeBytesAndExtract('22b.sql', 'CREATE OR REPLACE PROCEDURE my_proc AS BEGIN NULL; END;'.getBytes('UTF-8')) == null
        assert writeBytesAndExtract('22c.sql', new byte[0]) == null
        assert writeBytesAndExtract('22d.sql', '-- only comments\n/* nothing here */'.getBytes('UTF-8')) == null
    }

    runCase('null 또는 공백 filePath -> IllegalArgumentException') {
        boolean threwNull = false
        try { parser.extractPlSqlObjectName(null) } catch (IllegalArgumentException e) { threwNull = true }
        boolean threwBlank = false
        try { parser.extractPlSqlObjectName('   ') } catch (IllegalArgumentException e) { threwBlank = true }
        assert threwNull && threwBlank
    }

    // --- git diff --name-status 파싱 및 다건 추출 ---
    runCase('git diff --name-status 파싱 (A/M/T/R/C/D, 대소문자 .SQL 필터, 8진수 한글 경로, 공백 경로)') {
        String diffOutput = [
            'A\tsql/pkg_add.sql',
            'M\tsql/FN_MOD.SQL',
            'T\tsql/pkg_type.Sql',
            'D\tsql/pkg_deleted.sql',
            'R100\tsql/old_name.sql\tsql/new_name.SQL',
            'R095\tsql/was_sql.sql\tsql/now_text.txt',
            'R090\tsql/was_text.txt\tsql/now_sql.sql',
            'C080\tsql/src.sql\tsql/copied.sql',
            'M\tREADME.md',
            'A\tsql/pkg_spec.pks',
            'M\tsql/my spaced pkg.SQL',
            'A\t"sql/\\354\\243\\274\\353\\254\\270.sql"',
            'M\tsql/pkg_add.sql'
        ].join('\r\n') + '\r'

        List<String> paths = parser.extractFilePathsFromGitDiffNameStatus(diffOutput)
        assert paths == [
            'sql/pkg_add.sql',
            'sql/FN_MOD.SQL',
            'sql/pkg_type.Sql',
            'sql/new_name.SQL',
            'sql/now_sql.sql',
            'sql/copied.sql',
            'sql/my spaced pkg.SQL',
            'sql/주문.sql'
        ]
    }

    runCase('git diff --name-status 빈 입력 -> 빈 List 반환') {
        assert parser.extractFilePathsFromGitDiffNameStatus(null) == []
        assert parser.extractFilePathsFromGitDiffNameStatus('') == []
        assert parser.extractFilePathsFromGitDiffNameStatus('D\tsql/only_deleted.sql\nM\tREADME.md') == []
    }

    runCase('다건 추출: List 입력 (Spec+Body 1파일 합본은 1번만 반환, 비-.sql 제외)') {
        File pkgCombined = new File(tempDir, 'pkg_combined.SQL')
        pkgCombined.bytes = (
            'CREATE OR REPLACE PACKAGE pkg_combined AS\n  PROCEDURE p1;\nEND pkg_combined;\n/\n' +
            'CREATE OR REPLACE PACKAGE BODY pkg_combined AS\n  PROCEDURE p1 IS BEGIN NULL; END;\nEND pkg_combined;\n/\n'
        ).getBytes('UTF-8')

        File fnFile = new File(tempDir, 'fn_tax.sql')
        fnFile.bytes = '-- MS949 함수\r\nCREATE OR REPLACE FUNCTION hr.fn_tax RETURN NUMBER IS BEGIN RETURN 0; END;'.getBytes('MS949')

        File nonSqlFile = new File(tempDir, 'readme.md')
        nonSqlFile.text = 'not a sql file'

        List<String> names = parser.extractPlSqlObjectNames([
            pkgCombined.absolutePath,
            nonSqlFile.absolutePath,
            fnFile.absolutePath,
            pkgCombined.absolutePath
        ])
        assert names == ['PKG_COMBINED', 'FN_TAX']
    }

    runCase('다건 추출: String[] 배열 입력 및 null/빈 컬렉션/잘못된 타입 처리') {
        File f1 = new File(tempDir, 'arr_one.SQL')
        f1.bytes = 'CREATE OR REPLACE PACKAGE arr_pkg_one AS END;'.getBytes('UTF-8')
        File f2 = new File(tempDir, 'arr_two.sql')
        f2.bytes = 'CREATE OR REPLACE FUNCTION "Arr_Fn_Two" RETURN NUMBER IS BEGIN RETURN 1; END;'.getBytes('UTF-8')

        String[] arr = [f1.absolutePath, f2.absolutePath] as String[]
        assert parser.extractPlSqlObjectNames(arr) == ['ARR_PKG_ONE', 'Arr_Fn_Two']
        assert parser.extractPlSqlObjectNames(null) == []
        assert parser.extractPlSqlObjectNames([]) == []

        boolean threwBadType = false
        try { parser.extractPlSqlObjectNames('single_string_not_collection.sql') } catch (IllegalArgumentException e) { threwBadType = true }
        assert threwBadType
    }

    runCase('다건 추출: 존재하지 않는 .sql 파일 또는 미식별 .sql 파일 -> IllegalStateException') {
        String missingPath = new File(tempDir, 'does_not_exist.sql').absolutePath
        boolean threwMissing = false
        try {
            parser.extractPlSqlObjectNames([missingPath])
        } catch (IllegalStateException e) {
            threwMissing = e.message.contains('does_not_exist.sql')
        }
        assert threwMissing

        File unidentifiable = new File(tempDir, 'only_table.SQL')
        unidentifiable.bytes = 'CREATE TABLE t_sample (id NUMBER);'.getBytes('UTF-8')
        boolean threwUnidentified = false
        try {
            parser.extractPlSqlObjectNames([unidentifiable.absolutePath])
        } catch (IllegalStateException e) {
            threwUnidentified = e.message.contains('only_table.SQL')
        }
        assert threwUnidentified
    }

    runCase('End-to-End: extractPlSqlObjectNamesFromGitDiff (정상 + 미식별 에러)') {
        File subDir = new File(tempDir, 'diff_repo')
        subDir.mkdirs()

        File fAdd = new File(subDir, 'pkg_alpha.sql')
        fAdd.bytes = (
            'CREATE OR REPLACE PACKAGE pkg_alpha AS END;\n/\n' +
            'CREATE OR REPLACE PACKAGE BODY pkg_alpha AS END;\n/'
        ).getBytes('UTF-8')

        File fRenamed = new File(subDir, 'fn_beta.SQL')
        fRenamed.bytes = '-- 한글 MS949 주석\rCREATE OR REPLACE FUNCTION "Fn_Beta" RETURN NUMBER IS BEGIN RETURN 1; END;'.getBytes('MS949')

        File fKorean = new File(subDir, '주문.sql')
        fKorean.bytes = 'CREATE OR REPLACE PACKAGE "주문_PKG" AS END;'.getBytes('UTF-8')

        // 8진수 이스케이프 경로 테스트를 위해 한글 파일명 부분만 Git quote 형식으로 구성
        String quotedKoreanPath = "\"${subDir.absolutePath}/\\354\\243\\274\\353\\254\\270.sql\""
        String diffOutput = [
            "A\t${fAdd.absolutePath}",
            "D\t${subDir.absolutePath}/deleted_pkg.sql",
            "R100\t${subDir.absolutePath}/old_beta.sql\t${fRenamed.absolutePath}",
            "M\t${subDir.absolutePath}/notes.md",
            "A\t${quotedKoreanPath}"
        ].join('\n')

        List<String> extracted = parser.extractPlSqlObjectNamesFromGitDiff(diffOutput)
        assert extracted == ['PKG_ALPHA', 'Fn_Beta', '주문_PKG']

        // 미식별 .sql이 git diff에 포함된 경우 에러 발생 확인
        File fInvalid = new File(subDir, 'invalid_proc.sql')
        fInvalid.bytes = 'CREATE OR REPLACE PROCEDURE proc_not_supported AS BEGIN NULL; END;'.getBytes('UTF-8')
        String diffWithInvalid = "M\t${fAdd.absolutePath}\nA\t${fInvalid.absolutePath}\n"
        boolean threwOnDiff = false
        try {
            parser.extractPlSqlObjectNamesFromGitDiff(diffWithInvalid)
        } catch (IllegalStateException e) {
            threwOnDiff = e.message.contains('invalid_proc.sql')
        }
        assert threwOnDiff
    }

    // --- 간단한 로컬 수행 시간 측정 (100KB 파일 50회) ---
    String largeBody = '-- 100KB 테스트 파일\r\nCREATE OR REPLACE PACKAGE BODY pkg_perf_test IS\n' +
        ('  PROCEDURE p_dummy IS BEGIN NULL; END;\n' * 2500) + 'END pkg_perf_test;\n'
    File perfFile = new File(tempDir, 'perf_100kb.sql')
    perfFile.bytes = largeBody.getBytes('MS949')
    // warm-up
    5.times { parser.extractPlSqlObjectName(perfFile.absolutePath) }
    long startNs = System.nanoTime()
    50.times {
        assert parser.extractPlSqlObjectName(perfFile.absolutePath) == 'PKG_PERF_TEST'
    }
    long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
    println "----------------------------------------"
    println "결과: ${passed} passed, ${failed} failed"
    println "성능 참고 (100KB MS949 파일 로컬 파싱 50회 평균): ${String.format('%.2f', elapsedMs / 50.0)} ms/file"
} finally {
    tempDir.deleteDir()
}

if (failed > 0) {
    System.exit(1)
}
