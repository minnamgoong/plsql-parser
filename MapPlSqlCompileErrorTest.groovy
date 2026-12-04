import java.nio.file.Files

// 1. Jenkins @NonCPS 어노테이션 스텁을 메모리에 로드 (원본 MapPlSqlCompileError.groovy 무수정 테스트)
GroovyClassLoader gcl = new GroovyClassLoader(this.class.classLoader)
gcl.parseClass('''
package com.cloudbees.groovy.cps
import java.lang.annotation.Retention
import java.lang.annotation.RetentionPolicy

@Retention(RetentionPolicy.RUNTIME)
@interface NonCPS {}
''')

File scriptFile = new File('MapPlSqlCompileError.groovy')
assert scriptFile.exists() : "MapPlSqlCompileError.groovy not found at ${scriptFile.absolutePath}"

Script mapper = (Script) gcl.parseClass(scriptFile).newInstance()
mapper.metaClass.readFile = { Map args ->
    String enc = args.encoding ?: 'UTF-8'
    return new File(args.file as String).getText(enc)
}
mapper.metaClass.fileExists = { String path ->
    return new File(path).exists()
}
def loaded = mapper.run()
assert loaded.is(mapper) : 'Script should return this for Jenkins load compatibility'

File tempDir = Files.createTempDirectory('plsql-error-map-test').toFile()
int passed = 0
int failed = 0

def runCase = { String name, Closure testBody ->
    try {
        testBody.call()
        println "[PASS] ${name}"
        passed++
    } catch (Throwable t) {
        println "[FAIL] ${name} -> ${t.message}"
        t.printStackTrace(System.out)
        failed++
    }
}

try {
    // 공통 테스트용 .sql 파일 세트 준비 (실제 디렉터리 구조를 모사한 상대/전체 경로)
    File pkgDir = new File(tempDir, 'sql/pkg')
    File fnDir = new File(tempDir, 'sql/fn')
    pkgDir.mkdirs()
    fnDir.mkdirs()

    File fSpec = new File(pkgDir, 'pav4_aaa_spec.sql')
    fSpec.bytes = '''-- 패키지 스펙
CREATE OR REPLACE PACKAGE COXXX.PAV4_AAA AS
  PROCEDURE GET_ORDER;
END PAV4_AAA;
/
'''.getBytes('UTF-8')

    File fBody = new File(pkgDir, 'pav4_aaa_body.sql')
    fBody.bytes = '''/* 패키지 바디 (MS949 테스트: 믜쀍) */
CREATE OR REPLACE PACKAGE BODY COXXX.PAV4_AAA AS
  PROCEDURE GET_ORDER IS BEGIN NULL; END;
END PAV4_AAA;
/
'''.getBytes('MS949')

    File fFunc = new File(fnDir, 'fn_calc_amt.SQL')
    fFunc.bytes = '''CREATE OR REPLACE FUNCTION COXXX.FN_CALC_AMT(p_id NUMBER) RETURN NUMBER IS
BEGIN
  RETURN p_id;
END;
/
'''.getBytes('UTF-8')

    List<String> baseFiles = [fSpec.absolutePath, fBody.absolutePath, fFunc.absolutePath]

    // =========================================================================
    // 1. 카테고리 1: 내장 SQL 관련 에러 (PL/SQL: ORA-xxxxx, MESSAGE NUMBER: 0) - 21건
    // =========================================================================
    List<Map<String, Object>> cat1Cases = [
        [label: 'ORA-00904 (원본 샘플 - 컬럼 없음)',
         msg  : 'NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 26, POSITION: 67, TEXT:PL/SQL: ORA-00904:"S"."XXXID": invalid identifier, ATTRIBUTE: ERROR, MESSAGE NUMBER: 0',
         file : fBody.absolutePath, type: 'PACKAGE BODY', name: 'PAV4_AAA', line: 26, pos: 67, msgNo: 0,
         text : 'PL/SQL: ORA-00904:"S"."XXXID": invalid identifier'],
        [label: 'ORA-00904 (SQL 함수 없음 - FUNCTION)',
         msg  : 'NAME: COXXX.FN_CALC_AMT, TYPE: FUNCTION, LINE: 18, POSITION: 12, TEXT:PL/SQL: ORA-00904: "COXXX"."FN_UNKNOWN": invalid identifier, ATTRIBUTE: ERROR, MESSAGE NUMBER: 0',
         file : fFunc.absolutePath, type: 'FUNCTION', name: 'FN_CALC_AMT', line: 18, pos: 12, msgNo: 0,
         text : 'PL/SQL: ORA-00904: "COXXX"."FN_UNKNOWN": invalid identifier'],
        [label: 'ORA-00942 (table or view does not exist)',
         msg  : 'NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 41, POSITION: 14, TEXT:PL/SQL: ORA-00942: table or view does not exist, ATTRIBUTE: ERROR, MESSAGE NUMBER: 0',
         file : fBody.absolutePath, type: 'PACKAGE BODY', name: 'PAV4_AAA', line: 41, pos: 14, msgNo: 0,
         text : 'PL/SQL: ORA-00942: table or view does not exist'],
        [label: 'ORA-00913 (too many values)',
         msg  : 'NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 55, POSITION: 9, TEXT:PL/SQL: ORA-00913: too many values, ATTRIBUTE: ERROR, MESSAGE NUMBER: 0',
         file : fBody.absolutePath, type: 'PACKAGE BODY', name: 'PAV4_AAA', line: 55, pos: 9, msgNo: 0,
         text : 'PL/SQL: ORA-00913: too many values'],
        [label: 'ORA-00947 (not enough values)',
         msg  : 'NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 72, POSITION: 9, TEXT:PL/SQL: ORA-00947: not enough values, ATTRIBUTE: ERROR, MESSAGE NUMBER: 0',
         file : fBody.absolutePath, type: 'PACKAGE BODY', name: 'PAV4_AAA', line: 72, pos: 9, msgNo: 0,
         text : 'PL/SQL: ORA-00947: not enough values'],
        [label: 'ORA-00918 (column ambiguously defined)',
         msg  : 'NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 83, POSITION: 16, TEXT:PL/SQL: ORA-00918: column ambiguously defined, ATTRIBUTE: ERROR, MESSAGE NUMBER: 0',
         file : fBody.absolutePath, type: 'PACKAGE BODY', name: 'PAV4_AAA', line: 83, pos: 16, msgNo: 0,
         text : 'PL/SQL: ORA-00918: column ambiguously defined'],
        [label: 'ORA-01747 (TEXT 내부 쉼표 2개 포함)',
         msg  : 'NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 90, POSITION: 21, TEXT:PL/SQL: ORA-01747: invalid user.table.column, table.column, or column specification, ATTRIBUTE: ERROR, MESSAGE NUMBER: 0',
         file : fBody.absolutePath, type: 'PACKAGE BODY', name: 'PAV4_AAA', line: 90, pos: 21, msgNo: 0,
         text : 'PL/SQL: ORA-01747: invalid user.table.column, table.column, or column specification'],
        [label: 'ORA-00932 (inconsistent datatypes - FUNCTION)',
         msg  : 'NAME: COXXX.FN_CALC_AMT, TYPE: FUNCTION, LINE: 33, POSITION: 25, TEXT:PL/SQL: ORA-00932: inconsistent datatypes: expected DATE got NUMBER, ATTRIBUTE: ERROR, MESSAGE NUMBER: 0',
         file : fFunc.absolutePath, type: 'FUNCTION', name: 'FN_CALC_AMT', line: 33, pos: 25, msgNo: 0,
         text : 'PL/SQL: ORA-00932: inconsistent datatypes: expected DATE got NUMBER'],
        [label: 'ORA-01790 (UNION datatype mismatch)',
         msg  : 'NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 105, POSITION: 12, TEXT:PL/SQL: ORA-01790: expression must have same datatype as corresponding expression, ATTRIBUTE: ERROR, MESSAGE NUMBER: 0',
         file : fBody.absolutePath, type: 'PACKAGE BODY', name: 'PAV4_AAA', line: 105, pos: 12, msgNo: 0,
         text : 'PL/SQL: ORA-01790: expression must have same datatype as corresponding expression'],
        [label: 'ORA-00979 (not a GROUP BY expression)',
         msg  : 'NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 112, POSITION: 10, TEXT:PL/SQL: ORA-00979: not a GROUP BY expression, ATTRIBUTE: ERROR, MESSAGE NUMBER: 0',
         file : fBody.absolutePath, type: 'PACKAGE BODY', name: 'PAV4_AAA', line: 112, pos: 10, msgNo: 0,
         text : 'PL/SQL: ORA-00979: not a GROUP BY expression'],
        [label: 'ORA-00933 (SQL command not properly ended)',
         msg  : 'NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 120, POSITION: 44, TEXT:PL/SQL: ORA-00933: SQL command not properly ended, ATTRIBUTE: ERROR, MESSAGE NUMBER: 0',
         file : fBody.absolutePath, type: 'PACKAGE BODY', name: 'PAV4_AAA', line: 120, pos: 44, msgNo: 0,
         text : 'PL/SQL: ORA-00933: SQL command not properly ended'],
        [label: 'ORA-00936 (missing expression)',
         msg  : 'NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 125, POSITION: 18, TEXT:PL/SQL: ORA-00936: missing expression, ATTRIBUTE: ERROR, MESSAGE NUMBER: 0',
         file : fBody.absolutePath, type: 'PACKAGE BODY', name: 'PAV4_AAA', line: 125, pos: 18, msgNo: 0,
         text : 'PL/SQL: ORA-00936: missing expression'],
        [label: 'ORA-00907 (missing right parenthesis)',
         msg  : 'NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 131, POSITION: 30, TEXT:PL/SQL: ORA-00907: missing right parenthesis, ATTRIBUTE: ERROR, MESSAGE NUMBER: 0',
         file : fBody.absolutePath, type: 'PACKAGE BODY', name: 'PAV4_AAA', line: 131, pos: 30, msgNo: 0,
         text : 'PL/SQL: ORA-00907: missing right parenthesis'],
        [label: 'ORA-00923 (FROM keyword not found)',
         msg  : 'NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 138, POSITION: 22, TEXT:PL/SQL: ORA-00923: FROM keyword not found where expected, ATTRIBUTE: ERROR, MESSAGE NUMBER: 0',
         file : fBody.absolutePath, type: 'PACKAGE BODY', name: 'PAV4_AAA', line: 138, pos: 22, msgNo: 0,
         text : 'PL/SQL: ORA-00923: FROM keyword not found where expected'],
        [label: 'ORA-00980 (synonym translation invalid)',
         msg  : 'NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 145, POSITION: 15, TEXT:PL/SQL: ORA-00980: synonym translation is no longer valid, ATTRIBUTE: ERROR, MESSAGE NUMBER: 0',
         file : fBody.absolutePath, type: 'PACKAGE BODY', name: 'PAV4_AAA', line: 145, pos: 15, msgNo: 0,
         text : 'PL/SQL: ORA-00980: synonym translation is no longer valid'],
        [label: 'ORA-01775 (looping chain of synonyms)',
         msg  : 'NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 150, POSITION: 15, TEXT:PL/SQL: ORA-01775: looping chain of synonyms, ATTRIBUTE: ERROR, MESSAGE NUMBER: 0',
         file : fBody.absolutePath, type: 'PACKAGE BODY', name: 'PAV4_AAA', line: 150, pos: 15, msgNo: 0,
         text : 'PL/SQL: ORA-01775: looping chain of synonyms'],
        [label: 'ORA-02289 (sequence does not exist)',
         msg  : 'NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 162, POSITION: 28, TEXT:PL/SQL: ORA-02289: sequence does not exist, ATTRIBUTE: ERROR, MESSAGE NUMBER: 0',
         file : fBody.absolutePath, type: 'PACKAGE BODY', name: 'PAV4_AAA', line: 162, pos: 28, msgNo: 0,
         text : 'PL/SQL: ORA-02289: sequence does not exist'],
        [label: 'ORA-02019 (remote DB link not found)',
         msg  : 'NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 170, POSITION: 31, TEXT:PL/SQL: ORA-02019: connection description for remote database not found, ATTRIBUTE: ERROR, MESSAGE NUMBER: 0',
         file : fBody.absolutePath, type: 'PACKAGE BODY', name: 'PAV4_AAA', line: 170, pos: 31, msgNo: 0,
         text : 'PL/SQL: ORA-02019: connection description for remote database not found'],
        [label: 'ORA-04052 (remote object lookup error)',
         msg  : 'NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 175, POSITION: 19, TEXT:PL/SQL: ORA-04052: error occurred when looking up remote object COXXX.TB_REMOTE@DBLINK_A, ATTRIBUTE: ERROR, MESSAGE NUMBER: 0',
         file : fBody.absolutePath, type: 'PACKAGE BODY', name: 'PAV4_AAA', line: 175, pos: 19, msgNo: 0,
         text : 'PL/SQL: ORA-04052: error occurred when looking up remote object COXXX.TB_REMOTE@DBLINK_A'],
        [label: 'ORA-04063 (view has errors)',
         msg  : 'NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 182, POSITION: 14, TEXT:PL/SQL: ORA-04063: view "COXXX.V_ORDER_LIST" has errors, ATTRIBUTE: ERROR, MESSAGE NUMBER: 0',
         file : fBody.absolutePath, type: 'PACKAGE BODY', name: 'PAV4_AAA', line: 182, pos: 14, msgNo: 0,
         text : 'PL/SQL: ORA-04063: view "COXXX.V_ORDER_LIST" has errors'],
        [label: 'ORA-01031 (insufficient privileges)',
         msg  : 'NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 190, POSITION: 11, TEXT:PL/SQL: ORA-01031: insufficient privileges, ATTRIBUTE: ERROR, MESSAGE NUMBER: 0',
         file : fBody.absolutePath, type: 'PACKAGE BODY', name: 'PAV4_AAA', line: 190, pos: 11, msgNo: 0,
         text : 'PL/SQL: ORA-01031: insufficient privileges']
    ]

    // =========================================================================
    // 2. 카테고리 2: 식별자·함수·패키지 참조 및 의존성 에러 (PLS-xxxxx) - 15건
    // =========================================================================
    List<Map<String, Object>> cat2Cases = [
        [label: 'PLS-00201 (외부 패키지 미선언/권한 누락)',
         msg  : "NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 34, POSITION: 5, TEXT:PLS-00201: identifier 'COXXX.PKG_COMMON' must be declared, ATTRIBUTE: ERROR, MESSAGE NUMBER: 201",
         file : fBody.absolutePath, type: 'PACKAGE BODY', name: 'PAV4_AAA', line: 34, pos: 5, msgNo: 201,
         text : "PLS-00201: identifier 'COXXX.PKG_COMMON' must be declared"],
        [label: 'PLS-00201 (로컬 변수 미선언 - FUNCTION)',
         msg  : "NAME: COXXX.FN_CALC_AMT, TYPE: FUNCTION, LINE: 12, POSITION: 10, TEXT:PLS-00201: identifier 'V_TOTAL_AMT' must be declared, ATTRIBUTE: ERROR, MESSAGE NUMBER: 201",
         file : fFunc.absolutePath, type: 'FUNCTION', name: 'FN_CALC_AMT', line: 12, pos: 10, msgNo: 201,
         text : "PLS-00201: identifier 'V_TOTAL_AMT' must be declared"],
        [label: 'PLS-00221 (not a procedure or undefined)',
         msg  : "NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 48, POSITION: 7, TEXT:PLS-00221: 'SP_SAVE_DATA' is not a procedure or is undefined, ATTRIBUTE: ERROR, MESSAGE NUMBER: 221",
         file : fBody.absolutePath, type: 'PACKAGE BODY', name: 'PAV4_AAA', line: 48, pos: 7, msgNo: 221,
         text : "PLS-00221: 'SP_SAVE_DATA' is not a procedure or is undefined"],
        [label: 'PLS-00222 (no function with name exists)',
         msg  : "NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 53, POSITION: 16, TEXT:PLS-00222: no function with name 'FN_GET_RATE' exists in this scope, ATTRIBUTE: ERROR, MESSAGE NUMBER: 222",
         file : fBody.absolutePath, type: 'PACKAGE BODY', name: 'PAV4_AAA', line: 53, pos: 16, msgNo: 222,
         text : "PLS-00222: no function with name 'FN_GET_RATE' exists in this scope"],
        [label: 'PLS-00313 (not declared in this scope)',
         msg  : "NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 61, POSITION: 11, TEXT:PLS-00313: 'PROC_INTERNAL' not declared in this scope, ATTRIBUTE: ERROR, MESSAGE NUMBER: 313",
         file : fBody.absolutePath, type: 'PACKAGE BODY', name: 'PAV4_AAA', line: 61, pos: 11, msgNo: 313,
         text : "PLS-00313: 'PROC_INTERNAL' not declared in this scope"],
        [label: 'PLS-00302 (component must be declared)',
         msg  : "NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 68, POSITION: 24, TEXT:PLS-00302: component 'GET_USER_INFO' must be declared, ATTRIBUTE: ERROR, MESSAGE NUMBER: 302",
         file : fBody.absolutePath, type: 'PACKAGE BODY', name: 'PAV4_AAA', line: 68, pos: 24, msgNo: 302,
         text : "PLS-00302: component 'GET_USER_INFO' must be declared"],
        [label: 'PLS-00306 (wrong number or types of arguments)',
         msg  : "NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 77, POSITION: 9, TEXT:PLS-00306: wrong number or types of arguments in call to 'CALC_PRICE', ATTRIBUTE: ERROR, MESSAGE NUMBER: 306",
         file : fBody.absolutePath, type: 'PACKAGE BODY', name: 'PAV4_AAA', line: 77, pos: 9, msgNo: 306,
         text : "PLS-00306: wrong number or types of arguments in call to 'CALC_PRICE'"],
        [label: 'PLS-00307 (too many declarations match)',
         msg  : "NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 84, POSITION: 9, TEXT:PLS-00307: too many declarations of 'CALC_PRICE' match this call, ATTRIBUTE: ERROR, MESSAGE NUMBER: 307",
         file : fBody.absolutePath, type: 'PACKAGE BODY', name: 'PAV4_AAA', line: 84, pos: 9, msgNo: 307,
         text : "PLS-00307: too many declarations of 'CALC_PRICE' match this call"],
        [label: 'PLS-00304 (cannot compile body without spec)',
         msg  : "NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 1, POSITION: 14, TEXT:PLS-00304: cannot compile body of 'PAV4_AAA' without its specification, ATTRIBUTE: ERROR, MESSAGE NUMBER: 304",
         file : fBody.absolutePath, type: 'PACKAGE BODY', name: 'PAV4_AAA', line: 1, pos: 14, msgNo: 304,
         text : "PLS-00304: cannot compile body of 'PAV4_AAA' without its specification"],
        [label: 'PLS-00323 (spec declared, body missing)',
         msg  : "NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 15, POSITION: 13, TEXT:PLS-00323: subprogram or cursor 'GET_ORDER' is declared in a package specification and must be defined in the package body, ATTRIBUTE: ERROR, MESSAGE NUMBER: 323",
         file : fBody.absolutePath, type: 'PACKAGE BODY', name: 'PAV4_AAA', line: 15, pos: 13, msgNo: 323,
         text : "PLS-00323: subprogram or cursor 'GET_ORDER' is declared in a package specification and must be defined in the package body"],
        [label: 'PLS-00328 (forward declaration missing body)',
         msg  : "NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 22, POSITION: 13, TEXT:PLS-00328: A subprogram body must be defined for the forward declaration of 'HELPER_PROC'., ATTRIBUTE: ERROR, MESSAGE NUMBER: 328",
         file : fBody.absolutePath, type: 'PACKAGE BODY', name: 'PAV4_AAA', line: 22, pos: 13, msgNo: 328,
         text : "PLS-00328: A subprogram body must be defined for the forward declaration of 'HELPER_PROC'."],
        [label: 'PLS-00356 (table access - PACKAGE SPEC)',
         msg  : "NAME: COXXX.PAV4_AAA, TYPE: PACKAGE, LINE: 19, POSITION: 15, TEXT:PLS-00356: 'TB_ORDER' must name a table to which the user has access, ATTRIBUTE: ERROR, MESSAGE NUMBER: 356",
         file : fSpec.absolutePath, type: 'PACKAGE', name: 'PAV4_AAA', line: 19, pos: 15, msgNo: 356,
         text : "PLS-00356: 'TB_ORDER' must name a table to which the user has access"],
        [label: 'PLS-00904 (insufficient privilege / ACCESSIBLE BY)',
         msg  : 'NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 95, POSITION: 12, TEXT:PLS-00904: insufficient privilege to access object COXXX.PKG_SECRET, ATTRIBUTE: ERROR, MESSAGE NUMBER: 904',
         file : fBody.absolutePath, type: 'PACKAGE BODY', name: 'PAV4_AAA', line: 95, pos: 12, msgNo: 904,
         text : 'PLS-00904: insufficient privilege to access object COXXX.PKG_SECRET'],
        [label: 'PLS-00905 (object is invalid)',
         msg  : 'NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 102, POSITION: 9, TEXT:PLS-00905: object COXXX.PKG_BILLING is invalid, ATTRIBUTE: ERROR, MESSAGE NUMBER: 905',
         file : fBody.absolutePath, type: 'PACKAGE BODY', name: 'PAV4_AAA', line: 102, pos: 9, msgNo: 905,
         text : 'PLS-00905: object COXXX.PKG_BILLING is invalid'],
        [label: 'PLS-00907 (cannot load library unit)',
         msg  : 'NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 110, POSITION: 9, TEXT:PLS-00907: cannot load library unit COXXX.PKG_BILLING (referenced by COXXX.PAV4_AAA), ATTRIBUTE: ERROR, MESSAGE NUMBER: 907',
         file : fBody.absolutePath, type: 'PACKAGE BODY', name: 'PAV4_AAA', line: 110, pos: 9, msgNo: 907,
         text : 'PLS-00907: cannot load library unit COXXX.PKG_BILLING (referenced by COXXX.PAV4_AAA)']
    ]

    // =========================================================================
    // 3. 카테고리 3: 구문·타입·INTO·할당 에러 (PLS-xxxxx) - 15건
    // =========================================================================
    List<Map<String, Object>> cat3Cases = [
        [label: 'PLS-00103 (멀티라인 + 쉼표/기호 포함)',
         msg  : 'NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 14, POSITION: 8, TEXT:PLS-00103: Encountered the symbol "END" when expecting one of the following:\n   := . ( @ % ;, ATTRIBUTE: ERROR, MESSAGE NUMBER: 103',
         file : fBody.absolutePath, type: 'PACKAGE BODY', name: 'PAV4_AAA', line: 14, pos: 8, msgNo: 103,
         text : 'PLS-00103: Encountered the symbol "END" when expecting one of the following:\n   := . ( @ % ;'],
        [label: 'PLS-00204 (SQL 전용 함수 오용 - FUNCTION)',
         msg  : "NAME: COXXX.FN_CALC_AMT, TYPE: FUNCTION, LINE: 21, POSITION: 14, TEXT:PLS-00204: function or pseudo-column 'DECODE' may be used inside a SQL statement only, ATTRIBUTE: ERROR, MESSAGE NUMBER: 204",
         file : fFunc.absolutePath, type: 'FUNCTION', name: 'FN_CALC_AMT', line: 21, pos: 14, msgNo: 204,
         text : "PLS-00204: function or pseudo-column 'DECODE' may be used inside a SQL statement only"],
        [label: 'PLS-00231 (PL/SQL 전용 함수 SQL 오용)',
         msg  : "NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 29, POSITION: 33, TEXT:PLS-00231: function 'SQLERRM' may not be used in SQL, ATTRIBUTE: ERROR, MESSAGE NUMBER: 231",
         file : fBody.absolutePath, type: 'PACKAGE BODY', name: 'PAV4_AAA', line: 29, pos: 33, msgNo: 231,
         text : "PLS-00231: function 'SQLERRM' may not be used in SQL"],
        [label: 'PLS-00305 (선언 충돌 - PACKAGE SPEC)',
         msg  : "NAME: COXXX.PAV4_AAA, TYPE: PACKAGE, LINE: 11, POSITION: 5, TEXT:PLS-00305: previous use of 'G_STATUS' (at line 8) conflicts with this use, ATTRIBUTE: ERROR, MESSAGE NUMBER: 305",
         file : fSpec.absolutePath, type: 'PACKAGE', name: 'PAV4_AAA', line: 11, pos: 5, msgNo: 305,
         text : "PLS-00305: previous use of 'G_STATUS' (at line 8) conflicts with this use"],
        [label: 'PLS-00410 (TEXT 내부 쉼표 포함 - PACKAGE SPEC)',
         msg  : 'NAME: COXXX.PAV4_AAA, TYPE: PACKAGE, LINE: 24, POSITION: 5, TEXT:PLS-00410: duplicate fields in RECORD,TABLE or argument list are not permitted, ATTRIBUTE: ERROR, MESSAGE NUMBER: 410',
         file : fSpec.absolutePath, type: 'PACKAGE', name: 'PAV4_AAA', line: 24, pos: 5, msgNo: 410,
         text : 'PLS-00410: duplicate fields in RECORD,TABLE or argument list are not permitted'],
        [label: 'PLS-00320 (incomplete or malformed declaration)',
         msg  : 'NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 38, POSITION: 12, TEXT:PLS-00320: the declaration of the type of this expression is incomplete or malformed, ATTRIBUTE: ERROR, MESSAGE NUMBER: 320',
         file : fBody.absolutePath, type: 'PACKAGE BODY', name: 'PAV4_AAA', line: 38, pos: 12, msgNo: 320,
         text : 'PLS-00320: the declaration of the type of this expression is incomplete or malformed'],
        [label: 'PLS-00363 (cannot be used as assignment target - FUNCTION)',
         msg  : "NAME: COXXX.FN_CALC_AMT, TYPE: FUNCTION, LINE: 16, POSITION: 5, TEXT:PLS-00363: expression 'P_INPUT_ID' cannot be used as an assignment target, ATTRIBUTE: ERROR, MESSAGE NUMBER: 363",
         file : fFunc.absolutePath, type: 'FUNCTION', name: 'FN_CALC_AMT', line: 16, pos: 5, msgNo: 363,
         text : "PLS-00363: expression 'P_INPUT_ID' cannot be used as an assignment target"],
        [label: 'PLS-00364 (loop index variable use is invalid)',
         msg  : "NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 44, POSITION: 19, TEXT:PLS-00364: loop index variable 'REC' use is invalid, ATTRIBUTE: ERROR, MESSAGE NUMBER: 364",
         file : fBody.absolutePath, type: 'PACKAGE BODY', name: 'PAV4_AAA', line: 44, pos: 19, msgNo: 364,
         text : "PLS-00364: loop index variable 'REC' use is invalid"],
        [label: 'PLS-00382 (expression is of wrong type)',
         msg  : 'NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 50, POSITION: 15, TEXT:PLS-00382: expression is of wrong type, ATTRIBUTE: ERROR, MESSAGE NUMBER: 382',
         file : fBody.absolutePath, type: 'PACKAGE BODY', name: 'PAV4_AAA', line: 50, pos: 15, msgNo: 382,
         text : 'PLS-00382: expression is of wrong type'],
        [label: 'PLS-00386 (FETCH/INTO type mismatch)',
         msg  : "NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 62, POSITION: 22, TEXT:PLS-00386: type mismatch found at 'V_AMT' between FETCH cursor and INTO variables, ATTRIBUTE: ERROR, MESSAGE NUMBER: 386",
         file : fBody.absolutePath, type: 'PACKAGE BODY', name: 'PAV4_AAA', line: 62, pos: 22, msgNo: 386,
         text : "PLS-00386: type mismatch found at 'V_AMT' between FETCH cursor and INTO variables"],
        [label: 'PLS-00394 (FETCH INTO wrong number of values)',
         msg  : 'NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 65, POSITION: 5, TEXT:PLS-00394: wrong number of values in the INTO list of a FETCH statement, ATTRIBUTE: ERROR, MESSAGE NUMBER: 394',
         file : fBody.absolutePath, type: 'PACKAGE BODY', name: 'PAV4_AAA', line: 65, pos: 5, msgNo: 394,
         text : 'PLS-00394: wrong number of values in the INTO list of a FETCH statement'],
        [label: 'PLS-00428 (INTO clause expected)',
         msg  : 'NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 71, POSITION: 5, TEXT:PLS-00428: an INTO clause is expected in this SELECT statement, ATTRIBUTE: ERROR, MESSAGE NUMBER: 428',
         file : fBody.absolutePath, type: 'PACKAGE BODY', name: 'PAV4_AAA', line: 71, pos: 5, msgNo: 428,
         text : 'PLS-00428: an INTO clause is expected in this SELECT statement'],
        [label: 'PLS-00452 (violates pragma)',
         msg  : "NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 79, POSITION: 10, TEXT:PLS-00452: Subprogram 'FN_PURE' violates its associated pragma, ATTRIBUTE: ERROR, MESSAGE NUMBER: 452",
         file : fBody.absolutePath, type: 'PACKAGE BODY', name: 'PAV4_AAA', line: 79, pos: 10, msgNo: 452,
         text : "PLS-00452: Subprogram 'FN_PURE' violates its associated pragma"],
        [label: 'PLS-00487 (invalid reference to variable)',
         msg  : "NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 88, POSITION: 14, TEXT:PLS-00487: invalid reference to variable 'V_REC', ATTRIBUTE: ERROR, MESSAGE NUMBER: 487",
         file : fBody.absolutePath, type: 'PACKAGE BODY', name: 'PAV4_AAA', line: 88, pos: 14, msgNo: 487,
         text : "PLS-00487: invalid reference to variable 'V_REC'"],
        [label: 'PLS-00597 (INTO list wrong type)',
         msg  : "NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 93, POSITION: 27, TEXT:PLS-00597: expression 'V_LIST' in the INTO list is of wrong type, ATTRIBUTE: ERROR, MESSAGE NUMBER: 597",
         file : fBody.absolutePath, type: 'PACKAGE BODY', name: 'PAV4_AAA', line: 93, pos: 27, msgNo: 597,
         text : "PLS-00597: expression 'V_LIST' in the INTO list is of wrong type"]
    ]

    // =========================================================================
    // 4. 카테고리 4: 연쇄/래퍼 메시지 (MESSAGE NUMBER: 0) - 5건
    // =========================================================================
    List<Map<String, Object>> cat4WrapperCases = [
        [label: 'PL/SQL: SQL Statement ignored',
         msg  : 'NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 26, POSITION: 5, TEXT:PL/SQL: SQL Statement ignored, ATTRIBUTE: ERROR, MESSAGE NUMBER: 0',
         file : fBody.absolutePath, type: 'PACKAGE BODY', name: 'PAV4_AAA', line: 26, pos: 5, msgNo: 0,
         text : 'PL/SQL: SQL Statement ignored'],
        [label: 'PL/SQL: Statement ignored',
         msg  : 'NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 34, POSITION: 5, TEXT:PL/SQL: Statement ignored, ATTRIBUTE: ERROR, MESSAGE NUMBER: 0',
         file : fBody.absolutePath, type: 'PACKAGE BODY', name: 'PAV4_AAA', line: 34, pos: 5, msgNo: 0,
         text : 'PL/SQL: Statement ignored'],
        [label: 'PL/SQL: Declaration ignored (PACKAGE SPEC)',
         msg  : 'NAME: COXXX.PAV4_AAA, TYPE: PACKAGE, LINE: 19, POSITION: 5, TEXT:PL/SQL: Declaration ignored, ATTRIBUTE: ERROR, MESSAGE NUMBER: 0',
         file : fSpec.absolutePath, type: 'PACKAGE', name: 'PAV4_AAA', line: 19, pos: 5, msgNo: 0,
         text : 'PL/SQL: Declaration ignored'],
        [label: 'PL/SQL: Item ignored (PACKAGE SPEC)',
         msg  : 'NAME: COXXX.PAV4_AAA, TYPE: PACKAGE, LINE: 19, POSITION: 5, TEXT:PL/SQL: Item ignored, ATTRIBUTE: ERROR, MESSAGE NUMBER: 0',
         file : fSpec.absolutePath, type: 'PACKAGE', name: 'PAV4_AAA', line: 19, pos: 5, msgNo: 0,
         text : 'PL/SQL: Item ignored'],
        [label: 'PL/SQL: Compilation unit analysis terminated (LINE 0, POS 0)',
         msg  : 'NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 0, POSITION: 0, TEXT:PL/SQL: Compilation unit analysis terminated, ATTRIBUTE: ERROR, MESSAGE NUMBER: 0',
         file : fBody.absolutePath, type: 'PACKAGE BODY', name: 'PAV4_AAA', line: 0, pos: 0, msgNo: 0,
         text : 'PL/SQL: Compilation unit analysis terminated']
    ]

    List<Map<String, Object>> allErrorCases = []
    allErrorCases.addAll(cat1Cases)
    allErrorCases.addAll(cat2Cases)
    allErrorCases.addAll(cat3Cases)
    allErrorCases.addAll(cat4WrapperCases)

    // 56건 에러 개별 검증 (findErrorFile + mapCompileErrorsToFiles 상세 필드 일치 검증)
    for (Map<String, Object> tc : allErrorCases) {
        runCase("[단건] ${tc.label}") {
            String singlePath = mapper.findErrorFile(baseFiles, tc.msg as String)
            assert singlePath == tc.file : "Expected ${tc.file}, got ${singlePath}"

            Map res = mapper.mapCompileErrorsToFiles(baseFiles, tc.msg as String)
            assert res.errorFilePaths == [tc.file]
            assert res.unmatchedObjects.isEmpty()
            assert res.matchedFiles.size() == 1
            Map m = res.matchedFiles[0]
            assert m.filePath == tc.file
            assert m.schema == 'COXXX'
            assert m.objectType == tc.type
            assert m.objectName == tc.name
            assert m.matchType == 'SCHEMA_TYPE_NAME'
            assert m.errors.size() == 1
            Map e = m.errors[0]
            assert e.line == tc.line
            assert e.position == tc.pos
            assert e.text == tc.text : "Expected text [${tc.text}], got [${e.text}]"
            assert e.attribute == 'ERROR'
            assert e.messageNumber == tc.msgNo
        }
    }

    // =========================================================================
    // 5. 카테고리 4 경고 (PLW-xxxxx, ATTRIBUTE: WARNING) - 3건 (제외 / 포함 옵션)
    // =========================================================================
    String warningBlock = [
        'NAME: COXXX.FN_CALC_AMT, TYPE: FUNCTION, LINE: 1, POSITION: 1, TEXT:PLW-05018: unit FN_CALC_AMT omitted optional AUTHID clause; default value DEFINER used, ATTRIBUTE: WARNING, MESSAGE NUMBER: 5018',
        'NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 140, POSITION: 9, TEXT:PLW-06002: Unreachable code, ATTRIBUTE: WARNING, MESSAGE NUMBER: 6002',
        "NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 20, POSITION: 30, TEXT:PLW-07203: parameter 'P_OUT_TAB' may benefit from use of the NOCOPY compiler hint, ATTRIBUTE: WARNING, MESSAGE NUMBER: 7203"
    ].join('\n')

    runCase('[WARNING 기본 제외] PLW-05018 / PLW-06002 / PLW-07203 -> null / 빈 매칭') {
        assert mapper.findErrorFile(baseFiles, warningBlock) == null
        Map res = mapper.mapCompileErrorsToFiles(baseFiles, warningBlock)
        assert res.matchedFiles.isEmpty()
        assert res.errorFilePaths.isEmpty()
        assert res.unmatchedObjects.isEmpty()
    }

    runCase('[WARNING 포함 옵션] includeWarnings=true -> FUNCTION, PACKAGE BODY 모두 매칭') {
        assert mapper.findErrorFile(baseFiles, warningBlock, [includeWarnings: true]) == fFunc.absolutePath
        Map res = mapper.mapCompileErrorsToFiles(baseFiles, warningBlock, [includeWarnings: true])
        assert res.errorFilePaths == [fFunc.absolutePath, fBody.absolutePath]
        assert res.matchedFiles.size() == 2
        assert res.matchedFiles[0].errors.size() == 1
        assert res.matchedFiles[1].errors.size() == 2
        assert res.matchedFiles[0].errors[0].attribute == 'WARNING'
        assert res.matchedFiles[0].errors[0].messageNumber == 5018
    }

    // =========================================================================
    // 6. 전체 59건(에러 56건 + 경고 3건) 한꺼번에 멀티라인 입력 통합 검증
    // =========================================================================
    runCase('[통합] 전체 56개 에러 + 3개 경고 혼합 대량 문자열 일괄 파싱 및 그룹핑') {
        List<String> allLines = allErrorCases.collect { it.msg as String }
        allLines.add(warningBlock)
        String giantMessage = allLines.join('\r\n')

        Map res = mapper.mapCompileErrorsToFiles(baseFiles, giantMessage)
        assert res.unmatchedObjects.isEmpty()
        // 첫 등장이 fBody(ORA-00904), 두 번째가 fFunc(ORA-00904), 세 번째가 fSpec(PLS-00356)
        assert res.errorFilePaths == [fBody.absolutePath, fFunc.absolutePath, fSpec.absolutePath]
        assert mapper.findErrorFile(baseFiles, giantMessage) == fBody.absolutePath

        int totalErrors = res.matchedFiles.collect { it.errors.size() }.sum() as int
        assert totalErrors == allErrorCases.size() : "Expected ${allErrorCases.size()} errors, got ${totalErrors}"
    }

    // =========================================================================
    // 7. 실전 엣지 케이스 검증
    // =========================================================================
    runCase('[엣지] 한 .sql 파일에 PACKAGE(Spec) + PACKAGE BODY 합본 선언') {
        File fCombined = new File(pkgDir, 'pav4_combined.sql')
        fCombined.bytes = '''CREATE OR REPLACE PACKAGE COXXX.PAV4_COMB AS
  PROCEDURE P1;
END;
/
CREATE OR REPLACE PACKAGE BODY COXXX.PAV4_COMB AS
  PROCEDURE P1 IS BEGIN NULL; END;
END;
/
'''.getBytes('UTF-8')

        String specErr = "NAME: COXXX.PAV4_COMB, TYPE: PACKAGE, LINE: 2, POSITION: 10, TEXT:PLS-00356: 'NO_TBL' must name a table to which the user has access, ATTRIBUTE: ERROR, MESSAGE NUMBER: 356"
        String bodyErr = 'NAME: COXXX.PAV4_COMB, TYPE: PACKAGE BODY, LINE: 7, POSITION: 15, TEXT:PL/SQL: ORA-00942: table or view does not exist, ATTRIBUTE: ERROR, MESSAGE NUMBER: 0'

        assert mapper.findErrorFile(fCombined.absolutePath, specErr) == fCombined.absolutePath
        assert mapper.findErrorFile(fCombined.absolutePath, bodyErr) == fCombined.absolutePath
    }

    runCase('[엣지] 스키마 생략(.sql 무스키마 vs 에러 스키마 / 스키마 불일치 오매칭 방지)') {
        File fNoSchema = new File(pkgDir, 'no_schema_body.sql')
        fNoSchema.bytes = 'CREATE OR REPLACE PACKAGE BODY PAV4_NOSCH AS END;'.getBytes('UTF-8')

        File fOtherSchema = new File(pkgDir, 'other_schema_body.sql')
        fOtherSchema.bytes = 'CREATE OR REPLACE PACKAGE BODY OTHER_SCH.PAV4_CONFLICT AS END;'.getBytes('UTF-8')

        String errWithSchema = 'NAME: COXXX.PAV4_NOSCH, TYPE: PACKAGE BODY, LINE: 10, POSITION: 1, TEXT:PL/SQL: ORA-00942: table or view does not exist, ATTRIBUTE: ERROR, MESSAGE NUMBER: 0'
        Map r1 = mapper.mapCompileErrorsToFiles([fNoSchema.absolutePath], errWithSchema)
        assert r1.errorFilePaths == [fNoSchema.absolutePath]
        assert r1.matchedFiles[0].matchType == 'TYPE_NAME'
        assert r1.matchedFiles[0].schema == 'COXXX'

        // 에러는 COXXX.PAV4_CONFLICT인데 파일은 OTHER_SCH.PAV4_CONFLICT -> 매칭되면 안 됨!
        String errConflict = 'NAME: COXXX.PAV4_CONFLICT, TYPE: PACKAGE BODY, LINE: 10, POSITION: 1, TEXT:PL/SQL: ORA-00942: table or view does not exist, ATTRIBUTE: ERROR, MESSAGE NUMBER: 0'
        Map r2 = mapper.mapCompileErrorsToFiles([fOtherSchema.absolutePath], errConflict)
        assert r2.matchedFiles.isEmpty()
        assert r2.unmatchedObjects.size() == 1
        assert mapper.findErrorFile([fOtherSchema.absolutePath], errConflict) == null

        // 에러에 스키마 없음 + 파일에 스키마 있음 -> TYPE_NAME 매칭
        String errNoSchema = 'NAME: PAV4_CONFLICT, TYPE: PACKAGE BODY, LINE: 10, POSITION: 1, TEXT:PL/SQL: ORA-00942: table or view does not exist, ATTRIBUTE: ERROR, MESSAGE NUMBER: 0'
        assert mapper.findErrorFile([fOtherSchema.absolutePath], errNoSchema) == fOtherSchema.absolutePath
    }

    runCase('[엣지] 큰따옴표 대소문자 식별자 + 로그 접두사 + MESSAGE_NUMBER 밑줄 변형 + 한글 TEXT') {
        File fQuoted = new File(fnDir, 'quoted_fn.sql')
        fQuoted.bytes = 'CREATE OR REPLACE FUNCTION "CoXxx"."Fn_Mixed"(x NUMBER) RETURN NUMBER IS BEGIN RETURN x; END;'.getBytes('UTF-8')

        String errQuoted = '[ERROR] 2026-12-04 NAME: "CoXxx"."Fn_Mixed", TYPE: function, LINE: 1, POSITION: 40, TEXT:PLS-00201: 식별자 \'X_MISSING\'을(를) 선언해야 합니다, ATTRIBUTE: error, MESSAGE_NUMBER: 201'
        Map res = mapper.mapCompileErrorsToFiles(fQuoted.absolutePath, errQuoted)
        assert res.errorFilePaths == [fQuoted.absolutePath]
        assert res.matchedFiles[0].schema == 'CoXxx'
        assert res.matchedFiles[0].objectName == 'Fn_Mixed'
        assert res.matchedFiles[0].objectType == 'FUNCTION'
        assert res.matchedFiles[0].errors[0].text == "PLS-00201: 식별자 'X_MISSING'을(를) 선언해야 합니다"
    }

    runCase('[엣지] 앞 레코드가 비정상 잘림(ATTRIBUTE 누락)이어도 다음 정상 레코드 파싱 방어') {
        String brokenThenValid =
            'NAME: COXXX.BROKEN_PKG, TYPE: PACKAGE BODY, LINE: 1, POSITION: 1, TEXT:broken line without attribute\n' +
            'NAME: COXXX.FN_CALC_AMT, TYPE: FUNCTION, LINE: 9, POSITION: 3, TEXT:PL/SQL: ORA-00913: too many values, ATTRIBUTE: ERROR, MESSAGE NUMBER: 0'
        assert mapper.findErrorFile(baseFiles, brokenThenValid) == fFunc.absolutePath
    }

    runCase('[엣지] findErrorFileFromGitDiff + 8진수 한글 경로 + 단일 String/배열/빈 에러') {
        File fKorean = new File(fnDir, '주문함수.sql')
        fKorean.bytes = 'CREATE OR REPLACE FUNCTION COXXX."주문_FN" RETURN NUMBER IS BEGIN RETURN 1; END;'.getBytes('UTF-8')

        // UTF-8 bytes for 주문함수: \354\243\274\353\254\270\355\225\250\354\210\230
        String quotedKorean = "\"${fnDir.absolutePath}/\\354\\243\\274\\353\\254\\270\\355\\225\\250\\354\\210\\230.sql\""
        String diff = "A\t${fBody.absolutePath}\nM\t${quotedKorean}\nD\t${fSpec.absolutePath}\n"
        String errKorean = 'NAME: COXXX."주문_FN", TYPE: FUNCTION, LINE: 1, POSITION: 10, TEXT:PL/SQL: ORA-00904:"COL": invalid identifier, ATTRIBUTE: ERROR, MESSAGE NUMBER: 0'

        assert mapper.findErrorFileFromGitDiff(diff, errKorean) == fKorean.absolutePath
        assert mapper.findErrorFile(baseFiles as String[], '') == null
        assert mapper.findErrorFile(baseFiles, null) == null
    }

    runCase('[엣지] findErrorFile에 git diff --name-status --diff-filter=AM 출력(멀티라인 String) 직접 전달') {
        String gitDiffAm = [
            "A\t${fSpec.absolutePath}",
            "M\t${fBody.absolutePath}",
            "M\tREADME.md",
            "A\t${fFunc.absolutePath}"
        ].join('\r\n') + '\n'

        String bodyErr = 'NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 26, POSITION: 67, TEXT:PL/SQL: ORA-00904:"S"."XXXID": invalid identifier, ATTRIBUTE: ERROR, MESSAGE NUMBER: 0'
        String specErr = "NAME: COXXX.PAV4_AAA, TYPE: PACKAGE, LINE: 2, POSITION: 5, TEXT:PLS-00356: 'NO_TBL' must name a table to which the user has access, ATTRIBUTE: ERROR, MESSAGE NUMBER: 356"
        String fnErr = 'NAME: COXXX.FN_CALC_AMT, TYPE: FUNCTION, LINE: 3, POSITION: 10, TEXT:PL/SQL: ORA-00913: too many values, ATTRIBUTE: ERROR, MESSAGE NUMBER: 0'

        assert mapper.findErrorFile(gitDiffAm, bodyErr) == fBody.absolutePath
        assert mapper.findErrorFile(gitDiffAm, specErr) == fSpec.absolutePath
        assert mapper.findErrorFile(gitDiffAm, fnErr) == fFunc.absolutePath

        Map detail = mapper.mapCompileErrorsToFiles(gitDiffAm, bodyErr + '\n' + fnErr)
        assert detail.errorFilePaths == [fBody.absolutePath, fFunc.absolutePath]
    }

    runCase('[엣지] findErrorFile에 git diff --name-status --diff-filter=AM 출력(1줄 단일 String) 직접 전달') {
        String singleLineDiff = "M\t${fBody.absolutePath}\n"
        String bodyErr = 'NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 26, POSITION: 67, TEXT:PL/SQL: ORA-00904:"S"."XXXID": invalid identifier, ATTRIBUTE: ERROR, MESSAGE NUMBER: 0'

        assert mapper.findErrorFile(singleLineDiff, bodyErr) == fBody.absolutePath
    }

    runCase('[엣지] findErrorFile에 git diff --name-status .readLines() 리스트 / D 제외 / R100 / 8진수 한글 경로 직접 전달') {
        File fKorean = new File(fnDir, '주문함수2.sql')
        fKorean.bytes = 'CREATE OR REPLACE FUNCTION COXXX."주문_FN2" RETURN NUMBER IS BEGIN RETURN 1; END;'.getBytes('UTF-8')

        // UTF-8 bytes for 주문함수2: \354\243\274\353\254\270\355\225\250\354\210\2302
        String quotedKorean = "\"${fnDir.absolutePath}/\\354\\243\\274\\353\\254\\270\\355\\225\\250\\354\\210\\2302.sql\""
        List<String> diffLines = [
            "D\t${fSpec.absolutePath}",
            "R100\t${pkgDir.absolutePath}/old_body.sql\t${fBody.absolutePath}",
            "A\t${quotedKorean}",
            "M\tnotes.txt"
        ]

        String bodyErr = 'NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 10, POSITION: 5, TEXT:PL/SQL: ORA-00942: table or view does not exist, ATTRIBUTE: ERROR, MESSAGE NUMBER: 0'
        String specErr = "NAME: COXXX.PAV4_AAA, TYPE: PACKAGE, LINE: 2, POSITION: 5, TEXT:PLS-00356: 'NO_TBL' must name a table to which the user has access, ATTRIBUTE: ERROR, MESSAGE NUMBER: 356"
        String koreanErr = 'NAME: COXXX."주문_FN2", TYPE: FUNCTION, LINE: 1, POSITION: 10, TEXT:PL/SQL: ORA-00904:"COL": invalid identifier, ATTRIBUTE: ERROR, MESSAGE NUMBER: 0'

        assert mapper.findErrorFile(diffLines, bodyErr) == fBody.absolutePath
        assert mapper.findErrorFile(diffLines, specErr) == null // D 상태는 제외되어야 함
        assert mapper.findErrorFile(diffLines, koreanErr) == fKorean.absolutePath
    }

    runCase('[엣지] findErrorFile에 줄바꿈 경로 문자열(git diff --name-only 형식) 직접 전달') {
        String nameOnly = "${fSpec.absolutePath}\n${fBody.absolutePath}\nREADME.md\n"
        String bodyErr = 'NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 26, POSITION: 67, TEXT:PL/SQL: ORA-00904:"S"."XXXID": invalid identifier, ATTRIBUTE: ERROR, MESSAGE NUMBER: 0'

        assert mapper.findErrorFile(nameOnly, bodyErr) == fBody.absolutePath
    }

    println "----------------------------------------"
    println "테스트 완료: ${passed} passed, ${failed} failed"
} finally {
    tempDir.deleteDir()
}

if (failed > 0) {
    System.exit(1)
}
