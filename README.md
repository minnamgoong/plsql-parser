# plsql-parser

Jenkins Pipeline(Groovy CPS) 환경에서 Oracle PL/SQL(`.sql`) 파일의 오브젝트(`PACKAGE`, `PACKAGE BODY`, `FUNCTION`) 이름을 추출하고, JDBC 컴파일 에러 문자열을 분석해 **에러가 발생한 `.sql` 파일을 자동으로 식별**하기 위한 Groovy 라이브러리 모음입니다.

---

## 프로젝트 구성

| 파일 | 설명 |
| :--- | :--- |
| `ParsePlSqlFile.groovy` | `.sql` 파일 또는 `git diff --name-status` 출력에서 PL/SQL 오브젝트명(`PACKAGE`, `PACKAGE BODY`, `FUNCTION`)을 추출하는 라이브러리 |
| `MapPlSqlCompileError.groovy` | `.sql` 파일 목록과 JDBC 컴파일 에러 문자열(`NAME: ..., TYPE: ..., ...`)을 대조하여 에러가 발생한 오브젝트와 `.sql` 파일을 매핑하는 라이브러리 |
| `ParsePlSqlFileTest.groovy` | `ParsePlSqlFile.groovy` 로컬 단위 테스트 스크립트 |
| `MapPlSqlCompileErrorTest.groovy` | `MapPlSqlCompileError.groovy` 로컬 단위 테스트 스크립트 (64개 케이스) |

### 공통 특징
* **구형 Jenkins Pipeline 호환**: `workflow-basic-steps < 2.8.1` 호환을 위해 `readFile(..., encoding: 'ISO-8859-1')`로 원본 바이트를 무손실 로드하며, CPS 버그(`JENKINS-26481`) 회피를 위해 CPS 메서드는 인덱스 기반 `for` 루프를 사용하고 순수 연산은 모두 `@NonCPS`로 분리했습니다. 반환값은 CPS 직렬화 안전을 위해 순수 `Map` / `List` / `String`만 사용합니다.
* **인코딩 자동 판별**: 별도 인코딩 지정 없이 아래 순서로 파일 인코딩을 자동 감지합니다.  
  `BOM (UTF-32BE/LE, UTF-8, UTF-16BE/LE)` → `BOM 없는 UTF-16LE/BE` → `RFC 3629 엄격 UTF-8` → `MS949` → `EUC-KR` → `ISO-8859-1`
* **줄바꿈 및 주석/리터럴 안전 처리**: `CRLF`/`LF`/`CR` 혼용 정규화, 블록 주석(`/* ... */`), 한 줄 주석(`-- ...`), SQL*Plus 지시어(`REM`, `PROMPT`, `SPOOL`, `DEFINE` 등), 문자열 리터럴(`'...'`, `q'[...]'`) 내부의 가짜 `CREATE` 구문을 모두 제외합니다.
* **Oracle 식별자 규칙 준수**: 일반 식별자는 대문자로 정규화하고, 큰따옴표 식별자(`"Mixed_Case"`)는 따옴표를 제거하되 원래 대소문자를 유지합니다.

---

## 1. `ParsePlSqlFile.groovy`

`.sql` 파일이나 `git diff --name-status` 결과를 입력받아 배포/컴파일 대상 PL/SQL 오브젝트명(`PACKAGE`, `PACKAGE BODY`, `FUNCTION`)을 추출합니다.

### 주요 메서드

| 메서드 | 실행 컨텍스트 | 설명 | 반환 타입 |
| :--- | :---: | :--- | :--- |
| `extractPlSqlObjectName(String filePath)` | CPS | 단일 `.sql` 파일에서 오브젝트명 추출 (스키마명 제외, 미식별 시 `null`) | `String` |
| `extractPlSqlObjectNames(Object filePaths)` | CPS | 파일 경로 목록(`Collection<String>` 또는 `String[]`)에서 대상 `.sql` 파일의 오브젝트명 목록 일괄 추출 (중복 제거, 입력 순서 유지) | `List<String>` |
| `extractPlSqlObjectNamesFromGitDiff(String gitDiffOutput)` | CPS | `git diff --name-status` 출력에서 삭제(`D`)를 제외한 `.sql` 파일들의 오브젝트명 목록 추출 | `List<String>` |
| `extractFilePathsFromGitDiffNameStatus(String gitDiffOutput)` | `@NonCPS` | `git diff --name-status` 출력에서 삭제(`D`) 제외 `.sql` 파일 경로만 추출 (Git 8진수 한글 이스케이프 복원 포함) | `List<String>` |
| `extractPlSqlObjectNameFromSql(String sqlContent)` | `@NonCPS` | 이미 디코딩된 SQL 문자열에서 직접 오브젝트명 추출 | `String` |
| `extractPlSqlObjectNameFromBytes(byte[] rawBytes)` | `@NonCPS` | 원본 바이트 배열에서 인코딩 자동 판별 후 오브젝트명 추출 | `String` |
| `extractPlSqlObjectNameFromRawLatin1(String rawLatin1Content)` | `@NonCPS` | `ISO-8859-1`로 읽은 문자열에서 원본 바이트 복원 후 오브젝트명 추출 | `String` |

> **지원 DDL 패턴**: `CREATE [OR REPLACE] [EDITIONABLE | NONEDITIONABLE] (PACKAGE [BODY] | FUNCTION) [schema.]object_name`  
> (`CREATE TABLE`, `CREATE PROCEDURE` 등 비대상 객체는 식별하지 않습니다.)

### 사용 예제 및 호출 결과

#### 예제 1-1. 단일 `.sql` 파일에서 오브젝트명 추출 (`extractPlSqlObjectName`)

**입력 파일**
* `sql/pkg_order_body.sql`
  ```sql
  -- 주문 처리 패키지 바디 (MS949/UTF-8 모두 자동 감지)
  CREATE OR REPLACE PACKAGE BODY hr.pkg_order IS
    PROCEDURE proc_a IS BEGIN NULL; END;
  END pkg_order;
  /
  ```
* `sql/fn_calc_tax.sql`
  ```sql
  CREATE OR REPLACE EDITIONABLE FUNCTION "SCOTT"."Fn_Calc_Tax"(p_amt NUMBER) RETURN NUMBER IS
  BEGIN
    RETURN p_amt * 0.1;
  END;
  /
  ```
* `sql/create_table.sql`
  ```sql
  CREATE TABLE hr.tb_order (order_id NUMBER);
  ```

**호출 코드**
```groovy
def parser = load 'ParsePlSqlFile.groovy'

String obj1 = parser.extractPlSqlObjectName('sql/pkg_order_body.sql')
String obj2 = parser.extractPlSqlObjectName('sql/fn_calc_tax.sql')
String obj3 = parser.extractPlSqlObjectName('sql/create_table.sql')
```

**호출 결과**
```groovy
obj1 == 'PKG_ORDER'     // 일반 식별자는 대문자로 변환, 스키마(hr.) 제외
obj2 == 'Fn_Calc_Tax'   // 큰따옴표 식별자는 원래 대소문자 유지
obj3 == null            // TABLE은 비대상 객체이므로 null 반환
```

---

#### 예제 1-2. 여러 파일 목록에서 일괄 추출 (`extractPlSqlObjectNames`)

**호출 코드**
```groovy
def parser = load 'ParsePlSqlFile.groovy'

List<String> names = parser.extractPlSqlObjectNames([
    'sql/pkg_order_spec.sql',  // PACKAGE hr.pkg_order
    'sql/pkg_order_body.sql',  // PACKAGE BODY hr.pkg_order (중복 제거됨)
    'README.md',               // 비-.sql 파일은 자동 제외
    'sql/fn_calc_tax.SQL'      // 대문자 확장자(.SQL)도 지원
])
```

**호출 결과**
```groovy
['PKG_ORDER', 'Fn_Calc_Tax']
```

**예외 동작**
* 존재하지 않는 `.sql` 파일 경로 전달 시: `IllegalStateException: PL/SQL file does not exist: ...`
* `.sql` 파일이지만 `PACKAGE`/`FUNCTION` 선언이 없는 경우(예: `CREATE TABLE`, 빈 파일): `IllegalStateException: Failed to identify PL/SQL object name from file: ...`
* `Collection`이나 배열이 아닌 타입(예: 단일 `String`) 전달 시: `IllegalArgumentException`

---

#### 예제 1-3. `git diff --name-status` 출력 파싱 (`extractFilePathsFromGitDiffNameStatus`, `extractPlSqlObjectNamesFromGitDiff`)

**입력 (`gitDiffOutput`)**
```text
A	sql/pkg_order_spec.sql
M	sql/fn_calc_tax.SQL
D	sql/pkg_deleted.sql
R100	sql/old_pkg.sql	sql/new_pkg.sql
A	"sql/\354\243\274\353\254\270.sql"
M	README.md
```

**호출 코드**
```groovy
def parser = load 'ParsePlSqlFile.groovy'

// 1) 변경된 대상 .sql 파일 경로만 먼저 확인
List<String> sqlPaths = parser.extractFilePathsFromGitDiffNameStatus(gitDiffOutput)

// 2) 변경된 .sql 파일들의 오브젝트명 목록을 한 번에 추출
List<String> objectNames = parser.extractPlSqlObjectNamesFromGitDiff(gitDiffOutput)
```

**호출 결과**
```groovy
// sqlPaths (D 상태 및 README.md 제외, R은 변경 후 3번째 컬럼 사용, 8진수 한글 경로 UTF-8 복원)
[
    'sql/pkg_order_spec.sql',
    'sql/fn_calc_tax.SQL',
    'sql/new_pkg.sql',
    'sql/주문.sql'
]

// objectNames
['PKG_ORDER', 'Fn_Calc_Tax', 'NEW_PKG', '주문_PKG']
```

---

## 2. `MapPlSqlCompileError.groovy`

Oracle 12c에서 JDBC로 PL/SQL 컴파일/리컴파일을 수행한 Java 프로그램이 반환하는 에러 문자열을 파싱하여, **인풋으로 넣은 `.sql` 파일들 중 어느 패키지/함수가 에러를 냈고 해당 파일이 무엇인지** 식별합니다.

### 지원하는 에러 문자열 포맷
Oracle `*_ERRORS` 뷰 컬럼이 아래 key-value 형식으로 포맷팅된 문자열(단건 또는 개행으로 이어진 다건)을 파싱합니다.

```text
NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 26, POSITION: 67, TEXT:PL/SQL: ORA-00904:"S"."XXXID": invalid identifier, ATTRIBUTE: ERROR, MESSAGE NUMBER: 0
```

* `TEXT:` 뒤 공백 유무(`TEXT:PL/SQL:...` / `TEXT: PL/SQL:...`) 모두 지원합니다.
* `TEXT` 본문 안에 **쉼표(`,`)**(`ORA-01747`, `PLS-00410` 등), **콜론(`:`)**, **줄바꿈(`\n`)**(`PLS-00103` 등)이 포함되어 있어도 필드 경계 기반으로 안전하게 파싱합니다.
* `MESSAGE NUMBER:`와 `MESSAGE_NUMBER:` 표기를 모두 지원합니다.
* 로그 접두사(예: `[ERROR] 2026-12-04 NAME: ...`)가 앞에 붙어 있거나, 앞 레코드가 `ATTRIBUTE` 없이 비정상 잘림이 발생해도 다음 정상 레코드를 안전하게 파싱합니다.
* `ATTRIBUTE: WARNING`(`PLW-*` 컴파일 경고)은 기본적으로 에러 대상에서 제외됩니다(`includeWarnings: true` 옵션으로 포함 가능).

### 파일 매칭 규칙
1. 각 `.sql` 파일에서 선언된 `(schema, objectType, objectName)`을 모두 추출합니다. 한 파일에 `PACKAGE`와 `PACKAGE BODY`가 함께 들어 있는 합본 파일도 모두 등록됩니다.
2. 매칭 우선순위:
   * **1순위 (`SCHEMA_TYPE_NAME`)**: 에러와 `.sql` 파일 모두 스키마가 명시되어 있고 `(schema, objectType, objectName)`이 모두 일치할 때
   * **2순위 (`TYPE_NAME`)**: 에러 또는 `.sql` 파일 중 한쪽 이상에 스키마가 생략되어 있고 `(objectType, objectName)`이 일치할 때
   * **충돌 방어**: 에러(`COXXX.PAV4_AAA`)와 파일(`OTHER_SCH.PAV4_AAA`)에 스키마가 둘 다 명시되어 있는데 서로 다른 경우에는 오매칭을 방지하기 위해 매칭하지 않고 `unmatchedObjects`로 분류합니다.

### 주요 메서드

| 메서드 | 실행 컨텍스트 | 설명 | 반환 타입 |
| :--- | :---: | :--- | :--- |
| `findErrorFile(Object sqlFilePaths, String errorMessage, Map options = null)` | CPS | 에러를 낸 `.sql` 파일의 **입력 경로 1건**만 바로 반환 (없으면 `null`, 복수 매칭 시 첫 번째 파일 경로) | `String` |
| `findErrorFileFromGitDiff(String gitDiffOutput, String errorMessage, Map options = null)` | CPS | `git diff --name-status` 출력과 에러 문자열로 에러 파일 경로 1건 반환 | `String` |
| `findErrorFileFromSqlContents(Map<String, String> filePathToSqlContent, String errorMessage, Map options = null)` | `@NonCPS` | 메모리상의 `(filePath -> sqlContent)` 맵과 에러 문자열로 에러 파일 경로 1건 반환 | `String` |
| `mapCompileErrorsToFiles(Object sqlFilePaths, String errorMessage, Map options = null)` | CPS | 에러 오브젝트별 매칭 파일, 상세 에러 목록, 미매칭 오브젝트 전체 리포트 반환 | `Map<String, Object>` |
| `mapCompileErrorsFromGitDiff(String gitDiffOutput, String errorMessage, Map options = null)` | CPS | `git diff --name-status` 출력 기반 전체 매핑 리포트 반환 | `Map<String, Object>` |
| `mapCompileErrorsToSqlContents(Map<String, String> filePathToSqlContent, String errorMessage, Map options = null)` | `@NonCPS` | 디코딩된 SQL 본문 맵 기반 전체 매핑 리포트 반환 | `Map<String, Object>` |
| `mapCompileErrorsToRawLatin1Contents(Map<String, String> filePathToRawLatin1, String errorMessage, Map options = null)` | `@NonCPS` | `ISO-8859-1` 무손실 문자열 맵 기반 전체 매핑 리포트 반환 | `Map<String, Object>` |
| `parseCompileErrorMessages(String errorMessage, Map options = null)` | `@NonCPS` | 에러 문자열만 단독 파싱하여 구조화된 에러 리스트 반환 | `List<Map<String, Object>>` |
| `extractPlSqlObjectDeclarationsFromSql(String sqlContent)` | `@NonCPS` | SQL 본문에서 모든 `PACKAGE` / `PACKAGE BODY` / `FUNCTION` 선언(`[schema, objectType, objectName]`) 추출 | `List<Map<String, String>>` |
| `extractFilePathsFromGitDiffNameStatus(String gitDiffOutput)` | `@NonCPS` | `git diff --name-status` 출력에서 대상 `.sql` 파일 경로 목록 추출 | `List<String>` |

> `sqlFilePaths` 인자는 **단일 `String` 파일 경로**, **`Collection<String>`**, **`String[]`** 모두 받을 수 있습니다.

### 선택 옵션 (`options`)

| 키 | 타입 | 기본값 | 설명 |
| :--- | :---: | :---: | :--- |
| `includeWarnings` | `boolean` | `false` | `ATTRIBUTE: WARNING`(`PLW-*`) 항목을 결과에 포함할지 여부 |
| `failOnMissingFile` | `boolean` | `true` | 인풋 경로에 존재하지 않는 `.sql` 파일이 있을 때 `IllegalStateException` 발생 여부 (`false`면 건너뜀) |
| `failOnUnidentifiableFile` | `boolean` | `false` | `.sql` 파일에서 `PACKAGE`/`FUNCTION` 선언을 못 찾을 때 `IllegalStateException` 발생 여부 (`false`면 무시) |

### 사용 예제 및 호출 결과

#### 예제 2-1. 에러를 낸 `.sql` 파일 경로 하나만 바로 얻기 (`findErrorFile`)

**입력 파일 목록**
* `sql/pkg/pav4_aaa_spec.sql` (`CREATE OR REPLACE PACKAGE COXXX.PAV4_AAA AS ...`)
* `sql/pkg/pav4_aaa_body.sql` (`CREATE OR REPLACE PACKAGE BODY COXXX.PAV4_AAA AS ...`)
* `sql/fn/fn_calc_amt.SQL` (`CREATE OR REPLACE FUNCTION COXXX.FN_CALC_AMT ...`)

**입력 에러 문자열 (`errorMessage`)**
```text
NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 26, POSITION: 67, TEXT:PL/SQL: ORA-00904:"S"."XXXID": invalid identifier, ATTRIBUTE: ERROR, MESSAGE NUMBER: 0
```

**호출 코드**
```groovy
def mapper = load 'MapPlSqlCompileError.groovy'

List<String> files = [
    'sql/pkg/pav4_aaa_spec.sql',
    'sql/pkg/pav4_aaa_body.sql',
    'sql/fn/fn_calc_amt.SQL'
]

String errorFile = mapper.findErrorFile(files, errorMessage)
```

**호출 결과**
```groovy
'sql/pkg/pav4_aaa_body.sql'   // 입력 경로 그대로 반환 (Spec 파일과 정확히 구분됨)
```
* 에러가 없거나(`null`, `''`), `WARNING`만 있거나, 인풋 파일 목록에 매칭되는 오브젝트가 없으면 `null`을 반환합니다.

---

#### 예제 2-2. 상세 매핑 결과 조회 — 다중 에러·멀티라인·미매칭·경고 혼합 (`mapCompileErrorsToFiles`)

**입력 에러 문자열 (`errorMessage`)**
```text
NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 26, POSITION: 67, TEXT:PL/SQL: ORA-00904:"S"."XXXID": invalid identifier, ATTRIBUTE: ERROR, MESSAGE NUMBER: 0
NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 14, POSITION: 8, TEXT:PLS-00103: Encountered the symbol "END" when expecting one of the following:
   := . ( @ % ;, ATTRIBUTE: ERROR, MESSAGE NUMBER: 103
NAME: COXXX.FN_CALC_AMT, TYPE: FUNCTION, LINE: 1, POSITION: 1, TEXT:PLW-05018: unit FN_CALC_AMT omitted optional AUTHID clause; default value DEFINER used, ATTRIBUTE: WARNING, MESSAGE NUMBER: 5018
NAME: COXXX.PKG_NOT_IN_INPUT, TYPE: PACKAGE BODY, LINE: 10, POSITION: 5, TEXT:PL/SQL: ORA-00942: table or view does not exist, ATTRIBUTE: ERROR, MESSAGE NUMBER: 0
```

**호출 코드**
```groovy
def mapper = load 'MapPlSqlCompileError.groovy'

Map result = mapper.mapCompileErrorsToFiles([
    'sql/pkg/pav4_aaa_spec.sql',
    'sql/pkg/pav4_aaa_body.sql',
    'sql/fn/fn_calc_amt.SQL'
], errorMessage)
```

**호출 결과 (`result`)**
```groovy
[
  matchedFiles: [
    [
      filePath  : 'sql/pkg/pav4_aaa_body.sql',
      schema    : 'COXXX',
      objectType: 'PACKAGE BODY',
      objectName: 'PAV4_AAA',
      matchType : 'SCHEMA_TYPE_NAME',
      errors    : [
        [
          line         : 26,
          position     : 67,
          text         : 'PL/SQL: ORA-00904:"S"."XXXID": invalid identifier',
          attribute    : 'ERROR',
          messageNumber: 0
        ],
        [
          line         : 14,
          position     : 8,
          text         : 'PLS-00103: Encountered the symbol "END" when expecting one of the following:\n   := . ( @ % ;',
          attribute    : 'ERROR',
          messageNumber: 103
        ]
      ]
    ]
  ],
  unmatchedObjects: [
    [
      schema    : 'COXXX',
      objectType: 'PACKAGE BODY',
      objectName: 'PKG_NOT_IN_INPUT',
      errors    : [
        [
          line         : 10,
          position     : 5,
          text         : 'PL/SQL: ORA-00942: table or view does not exist',
          attribute    : 'ERROR',
          messageNumber: 0
        ]
      ]
    ]
  ],
  errorFilePaths: ['sql/pkg/pav4_aaa_body.sql']
]
```
> `COXXX.FN_CALC_AMT`의 `PLW-05018`은 `ATTRIBUTE: WARNING`이므로 기본값(`includeWarnings: false`)에서 제외되었습니다.  
> 경고를 포함하려면 `mapper.mapCompileErrorsToFiles(files, errorMessage, [includeWarnings: true])`로 호출합니다.

---

#### 예제 2-3. 에러 문자열 단독 파싱 (`parseCompileErrorMessages`)

**호출 코드**
```groovy
def mapper = load 'MapPlSqlCompileError.groovy'

List<Map<String, Object>> parsed = mapper.parseCompileErrorMessages(
    'NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 90, POSITION: 21, ' +
    'TEXT:PL/SQL: ORA-01747: invalid user.table.column, table.column, or column specification, ' +
    'ATTRIBUTE: ERROR, MESSAGE NUMBER: 0'
)
```

**호출 결과**
```groovy
[
  [
    schema       : 'COXXX',
    objectType   : 'PACKAGE BODY',
    objectName   : 'PAV4_AAA',
    line         : 90,
    position     : 21,
    text         : 'PL/SQL: ORA-01747: invalid user.table.column, table.column, or column specification',
    attribute    : 'ERROR',
    messageNumber: 0
  ]
]
```

---

#### 예제 2-4. SQL 본문에서 선언된 모든 오브젝트 추출 (`extractPlSqlObjectDeclarationsFromSql`)

**호출 코드**
```groovy
def mapper = load 'MapPlSqlCompileError.groovy'

String combinedSql = '''
CREATE OR REPLACE PACKAGE COXXX.PAV4_AAA AS
  PROCEDURE GET_ORDER;
END;
/
CREATE OR REPLACE PACKAGE BODY COXXX.PAV4_AAA AS
  PROCEDURE GET_ORDER IS BEGIN NULL; END;
END;
/
'''

List<Map<String, String>> decls = mapper.extractPlSqlObjectDeclarationsFromSql(combinedSql)
```

**호출 결과**
```groovy
[
  [schema: 'COXXX', objectType: 'PACKAGE',      objectName: 'PAV4_AAA'],
  [schema: 'COXXX', objectType: 'PACKAGE BODY', objectName: 'PAV4_AAA']
]
```

---

## 3. Jenkinsfile 통합 사용 예제

Git 변경분에서 배포 대상 PL/SQL 오브젝트를 파악하고, 컴파일 에러 발생 시 어떤 `.sql` 파일이 문제인지 식별하는 전형적인 파이프라인 예시입니다.

```groovy
node {
    checkout scm

    def parser = load 'ParsePlSqlFile.groovy'
    def errorMapper = load 'MapPlSqlCompileError.groovy'

    // 1. 이전 커밋 대비 변경된 .sql 파일 및 오브젝트명 추출
    String diffOutput = sh(
        script: 'git -c core.quotepath=false diff --name-status HEAD~1 HEAD',
        returnStdout: true
    )
    List<String> targetSqlFiles = parser.extractFilePathsFromGitDiffNameStatus(diffOutput)
    List<String> targetObjects = parser.extractPlSqlObjectNames(targetSqlFiles)

    echo "대상 SQL 파일: ${targetSqlFiles}"
    echo "대상 오브젝트: ${targetObjects}"

    // 2. JDBC 컴파일 프로그램 실행 (에러 시 NAME: ..., TYPE: ... 형태 문자열 반환 가정)
    String compileErrorOutput = runJdbcPlSqlCompile(targetSqlFiles)

    // 3-A. 에러 파일 경로 1건만 간단히 확인하는 경우
    String failedFile = errorMapper.findErrorFile(targetSqlFiles, compileErrorOutput)
    if (failedFile != null) {
        echo "컴파일 에러 발생 파일: ${failedFile}"
    }

    // 3-B. 여러 파일의 상세 에러 내역까지 리포팅하는 경우
    Map errorReport = errorMapper.mapCompileErrorsToFiles(targetSqlFiles, compileErrorOutput)
    if (!errorReport.errorFilePaths.isEmpty()) {
        for (int i = 0; i < errorReport.matchedFiles.size(); i++) {
            Map item = errorReport.matchedFiles.get(i)
            echo "[FAIL] ${item.filePath} (${item.objectType} ${item.objectName}) - ${item.errors.size()}건"
        }
        error "PL/SQL 컴파일 실패: ${errorReport.errorFilePaths}"
    }
}
```

---

## 4. 로컬 단위 테스트 실행 방법

로컬 환경의 Groovy(Jenkins Pipeline과 동일한 Groovy 2.4 계열 권장)로 각 테스트 스크립트를 실행할 수 있습니다. 테스트 스크립트는 Jenkins `@NonCPS` 어노테이션과 `readFile`/`fileExists` 스텝을 메모리에서 모킹하여 원본 라이브러리를 수정 없이 검증합니다.

```bash
# ParsePlSqlFile.groovy 테스트
groovy ParsePlSqlFileTest.groovy

# MapPlSqlCompileError.groovy 테스트 (64개 케이스)
groovy MapPlSqlCompileErrorTest.groovy
```

> SDKMAN으로 Groovy가 설치된 macOS 환경 예시:
> ```bash
> ~/.sdkman/candidates/groovy/current/bin/groovy ParsePlSqlFileTest.groovy
> ~/.sdkman/candidates/groovy/current/bin/groovy MapPlSqlCompileErrorTest.groovy
> ```

Jenkins Pipeline(Groovy CPS) 환경에서 Oracle PL/SQL(`.sql`) 파일의 오브젝트(`PACKAGE`, `PACKAGE BODY`, `FUNCTION`) 이름을 추출하고, JDBC 컴파일 에러 문자열을 분석해 **에러가 발생한 `.sql` 파일을 자동으로 식별**하기 위한 Groovy 라이브러리 모음입니다.

---

## 프로젝트 구성

| 파일 | 설명 |
| :--- | :--- |
| `ParsePlSqlFile.groovy` | `.sql` 파일 또는 `git diff --name-status` 출력에서 PL/SQL 오브젝트명(`PACKAGE`, `PACKAGE BODY`, `FUNCTION`)을 추출하는 라이브러리 |
| `MapPlSqlCompileError.groovy` | `.sql` 파일 목록과 JDBC 컴파일 에러 문자열(`NAME: ..., TYPE: ..., ...`)을 대조하여 에러가 발생한 오브젝트와 `.sql` 파일을 매핑하는 라이브러리 |
| `ParsePlSqlFileTest.groovy` | `ParsePlSqlFile.groovy` 로컬 단위 테스트 스크립트 |
| `MapPlSqlCompileErrorTest.groovy` | `MapPlSqlCompileError.groovy` 로컬 단위 테스트 스크립트 (64개 케이스) |

### 공통 특징
* **구형 Jenkins Pipeline 호환**: `workflow-basic-steps < 2.8.1` 호환을 위해 `readFile(..., encoding: 'ISO-8859-1')`로 원본 바이트를 무손실 로드하며, CPS 버그(`JENKINS-26481`) 회피를 위해 CPS 메서드는 인덱스 기반 `for` 루프를 사용하고 순수 연산은 모두 `@NonCPS`로 분리했습니다. 반환값은 CPS 직렬화 안전을 위해 순수 `Map` / `List` / `String`만 사용합니다.
* **인코딩 자동 판별**: 별도 인코딩 지정 없이 아래 순서로 파일 인코딩을 자동 감지합니다.  
  `BOM (UTF-32BE/LE, UTF-8, UTF-16BE/LE)` → `BOM 없는 UTF-16LE/BE` → `RFC 3629 엄격 UTF-8` → `MS949` → `EUC-KR` → `ISO-8859-1`
* **줄바꿈 및 주석/리터럴 안전 처리**: `CRLF`/`LF`/`CR` 혼용 정규화, 블록 주석(`/* ... */`), 한 줄 주석(`-- ...`), SQL*Plus 지시어(`REM`, `PROMPT`, `SPOOL`, `DEFINE` 등), 문자열 리터럴(`'...'`, `q'[...]'`) 내부의 가짜 `CREATE` 구문을 모두 제외합니다.
* **Oracle 식별자 규칙 준수**: 일반 식별자는 대문자로 정규화하고, 큰따옴표 식별자(`"Mixed_Case"`)는 따옴표를 제거하되 원래 대소문자를 유지합니다.

---

## 1. `ParsePlSqlFile.groovy`

`.sql` 파일이나 `git diff --name-status` 결과를 입력받아 배포/컴파일 대상 PL/SQL 오브젝트명(`PACKAGE`, `PACKAGE BODY`, `FUNCTION`)을 추출합니다.

### 주요 메서드

| 메서드 | 실행 컨텍스트 | 설명 | 반환 타입 |
| :--- | :---: | :--- | :--- |
| `extractPlSqlObjectName(String filePath)` | CPS | 단일 `.sql` 파일에서 오브젝트명 추출 (스키마명 제외, 미식별 시 `null`) | `String` |
| `extractPlSqlObjectNames(Object filePaths)` | CPS | 파일 경로 목록(`Collection<String>` 또는 `String[]`)에서 대상 `.sql` 파일의 오브젝트명 목록 일괄 추출 (중복 제거, 입력 순서 유지) | `List<String>` |
| `extractPlSqlObjectNamesFromGitDiff(String gitDiffOutput)` | CPS | `git diff --name-status` 출력에서 삭제(`D`)를 제외한 `.sql` 파일들의 오브젝트명 목록 추출 | `List<String>` |
| `extractFilePathsFromGitDiffNameStatus(String gitDiffOutput)` | `@NonCPS` | `git diff --name-status` 출력에서 삭제(`D`) 제외 `.sql` 파일 경로만 추출 (Git 8진수 한글 이스케이프 복원 포함) | `List<String>` |
| `extractPlSqlObjectNameFromSql(String sqlContent)` | `@NonCPS` | 이미 디코딩된 SQL 문자열에서 직접 오브젝트명 추출 | `String` |
| `extractPlSqlObjectNameFromBytes(byte[] rawBytes)` | `@NonCPS` | 원본 바이트 배열에서 인코딩 자동 판별 후 오브젝트명 추출 | `String` |
| `extractPlSqlObjectNameFromRawLatin1(String rawLatin1Content)` | `@NonCPS` | `ISO-8859-1`로 읽은 문자열에서 원본 바이트 복원 후 오브젝트명 추출 | `String` |

> **지원 DDL 패턴**: `CREATE [OR REPLACE] [EDITIONABLE | NONEDITIONABLE] (PACKAGE [BODY] | FUNCTION) [schema.]object_name`  
> (`CREATE TABLE`, `CREATE PROCEDURE` 등 비대상 객체는 식별하지 않습니다.)

### 사용 예제 및 호출 결과

#### 예제 1-1. 단일 `.sql` 파일에서 오브젝트명 추출 (`extractPlSqlObjectName`)

**입력 파일**
* `sql/pkg_order_body.sql`
  ```sql
  -- 주문 처리 패키지 바디 (MS949/UTF-8 모두 자동 감지)
  CREATE OR REPLACE PACKAGE BODY hr.pkg_order IS
    PROCEDURE proc_a IS BEGIN NULL; END;
  END pkg_order;
  /
  ```
* `sql/fn_calc_tax.sql`
  ```sql
  CREATE OR REPLACE EDITIONABLE FUNCTION "SCOTT"."Fn_Calc_Tax"(p_amt NUMBER) RETURN NUMBER IS
  BEGIN
    RETURN p_amt * 0.1;
  END;
  /
  ```
* `sql/create_table.sql`
  ```sql
  CREATE TABLE hr.tb_order (order_id NUMBER);
  ```

**호출 코드**
```groovy
def parser = load 'ParsePlSqlFile.groovy'

String obj1 = parser.extractPlSqlObjectName('sql/pkg_order_body.sql')
String obj2 = parser.extractPlSqlObjectName('sql/fn_calc_tax.sql')
String obj3 = parser.extractPlSqlObjectName('sql/create_table.sql')
```

**호출 결과**
```groovy
obj1 == 'PKG_ORDER'     // 일반 식별자는 대문자로 변환, 스키마(hr.) 제외
obj2 == 'Fn_Calc_Tax'   // 큰따옴표 식별자는 원래 대소문자 유지
obj3 == null            // TABLE은 비대상 객체이므로 null 반환
```

---

#### 예제 1-2. 여러 파일 목록에서 일괄 추출 (`extractPlSqlObjectNames`)

**호출 코드**
```groovy
def parser = load 'ParsePlSqlFile.groovy'

List<String> names = parser.extractPlSqlObjectNames([
    'sql/pkg_order_spec.sql',  // PACKAGE hr.pkg_order
    'sql/pkg_order_body.sql',  // PACKAGE BODY hr.pkg_order (중복 제거됨)
    'README.md',               // 비-.sql 파일은 자동 제외
    'sql/fn_calc_tax.SQL'      // 대문자 확장자(.SQL)도 지원
])
```

**호출 결과**
```groovy
['PKG_ORDER', 'Fn_Calc_Tax']
```

**예외 동작**
* 존재하지 않는 `.sql` 파일 경로 전달 시: `IllegalStateException: PL/SQL file does not exist: ...`
* `.sql` 파일이지만 `PACKAGE`/`FUNCTION` 선언이 없는 경우(예: `CREATE TABLE`, 빈 파일): `IllegalStateException: Failed to identify PL/SQL object name from file: ...`
* `Collection`이나 배열이 아닌 타입(예: 단일 `String`) 전달 시: `IllegalArgumentException`

---

#### 예제 1-3. `git diff --name-status` 출력 파싱 (`extractFilePathsFromGitDiffNameStatus`, `extractPlSqlObjectNamesFromGitDiff`)

**입력 (`gitDiffOutput`)**
```text
A	sql/pkg_order_spec.sql
M	sql/fn_calc_tax.SQL
D	sql/pkg_deleted.sql
R100	sql/old_pkg.sql	sql/new_pkg.sql
A	"sql/\354\243\274\353\254\270.sql"
M	README.md
```

**호출 코드**
```groovy
def parser = load 'ParsePlSqlFile.groovy'

// 1) 변경된 대상 .sql 파일 경로만 먼저 확인
List<String> sqlPaths = parser.extractFilePathsFromGitDiffNameStatus(gitDiffOutput)

// 2) 변경된 .sql 파일들의 오브젝트명 목록을 한 번에 추출
List<String> objectNames = parser.extractPlSqlObjectNamesFromGitDiff(gitDiffOutput)
```

**호출 결과**
```groovy
// sqlPaths (D 상태 및 README.md 제외, R은 변경 후 3번째 컬럼 사용, 8진수 한글 경로 UTF-8 복원)
[
    'sql/pkg_order_spec.sql',
    'sql/fn_calc_tax.SQL',
    'sql/new_pkg.sql',
    'sql/주문.sql'
]

// objectNames
['PKG_ORDER', 'Fn_Calc_Tax', 'NEW_PKG', '주문_PKG']
```

---

## 2. `MapPlSqlCompileError.groovy`

Oracle 12c에서 JDBC로 PL/SQL 컴파일/리컴파일을 수행한 Java 프로그램이 반환하는 에러 문자열을 파싱하여, **인풋으로 넣은 `.sql` 파일들 중 어느 패키지/함수가 에러를 냈고 해당 파일이 무엇인지** 식별합니다.

### 지원하는 에러 문자열 포맷
Oracle `*_ERRORS` 뷰 컬럼이 아래 key-value 형식으로 포맷팅된 문자열(단건 또는 개행으로 이어진 다건)을 파싱합니다.

```text
NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 26, POSITION: 67, TEXT:PL/SQL: ORA-00904:"S"."XXXID": invalid identifier, ATTRIBUTE: ERROR, MESSAGE NUMBER: 0
```

* `TEXT:` 뒤 공백 유무(`TEXT:PL/SQL:...` / `TEXT: PL/SQL:...`) 모두 지원합니다.
* `TEXT` 본문 안에 **쉼표(`,`)**(`ORA-01747`, `PLS-00410` 등), **콜론(`:`)**, **줄바꿈(`\n`)**(`PLS-00103` 등)이 포함되어 있어도 필드 경계 기반으로 안전하게 파싱합니다.
* `MESSAGE NUMBER:`와 `MESSAGE_NUMBER:` 표기를 모두 지원합니다.
* 로그 접두사(예: `[ERROR] 2026-12-04 NAME: ...`)가 앞에 붙어 있거나, 앞 레코드가 `ATTRIBUTE` 없이 비정상 잘림이 발생해도 다음 정상 레코드를 안전하게 파싱합니다.
* `ATTRIBUTE: WARNING`(`PLW-*` 컴파일 경고)은 기본적으로 에러 대상에서 제외됩니다(`includeWarnings: true` 옵션으로 포함 가능).

### 파일 매칭 규칙
1. 각 `.sql` 파일에서 선언된 `(schema, objectType, objectName)`을 모두 추출합니다. 한 파일에 `PACKAGE`와 `PACKAGE BODY`가 함께 들어 있는 합본 파일도 모두 등록됩니다.
2. 매칭 우선순위:
   * **1순위 (`SCHEMA_TYPE_NAME`)**: 에러와 `.sql` 파일 모두 스키마가 명시되어 있고 `(schema, objectType, objectName)`이 모두 일치할 때
   * **2순위 (`TYPE_NAME`)**: 에러 또는 `.sql` 파일 중 한쪽 이상에 스키마가 생략되어 있고 `(objectType, objectName)`이 일치할 때
   * **충돌 방어**: 에러(`COXXX.PAV4_AAA`)와 파일(`OTHER_SCH.PAV4_AAA`)에 스키마가 둘 다 명시되어 있는데 서로 다른 경우에는 오매칭을 방지하기 위해 매칭하지 않고 `unmatchedObjects`로 분류합니다.

### 주요 메서드

| 메서드 | 실행 컨텍스트 | 설명 | 반환 타입 |
| :--- | :---: | :--- | :--- |
| `findErrorFile(Object sqlFilePaths, String errorMessage, Map options = null)` | CPS | 에러를 낸 `.sql` 파일의 **입력 경로 1건**만 바로 반환 (없으면 `null`, 복수 매칭 시 첫 번째 파일 경로) | `String` |
| `findErrorFileFromGitDiff(String gitDiffOutput, String errorMessage, Map options = null)` | CPS | `git diff --name-status` 출력과 에러 문자열로 에러 파일 경로 1건 반환 | `String` |
| `findErrorFileFromSqlContents(Map<String, String> filePathToSqlContent, String errorMessage, Map options = null)` | `@NonCPS` | 메모리상의 `(filePath -> sqlContent)` 맵과 에러 문자열로 에러 파일 경로 1건 반환 | `String` |
| `mapCompileErrorsToFiles(Object sqlFilePaths, String errorMessage, Map options = null)` | CPS | 에러 오브젝트별 매칭 파일, 상세 에러 목록, 미매칭 오브젝트 전체 리포트 반환 | `Map<String, Object>` |
| `mapCompileErrorsFromGitDiff(String gitDiffOutput, String errorMessage, Map options = null)` | CPS | `git diff --name-status` 출력 기반 전체 매핑 리포트 반환 | `Map<String, Object>` |
| `mapCompileErrorsToSqlContents(Map<String, String> filePathToSqlContent, String errorMessage, Map options = null)` | `@NonCPS` | 디코딩된 SQL 본문 맵 기반 전체 매핑 리포트 반환 | `Map<String, Object>` |
| `mapCompileErrorsToRawLatin1Contents(Map<String, String> filePathToRawLatin1, String errorMessage, Map options = null)` | `@NonCPS` | `ISO-8859-1` 무손실 문자열 맵 기반 전체 매핑 리포트 반환 | `Map<String, Object>` |
| `parseCompileErrorMessages(String errorMessage, Map options = null)` | `@NonCPS` | 에러 문자열만 단독 파싱하여 구조화된 에러 리스트 반환 | `List<Map<String, Object>>` |
| `extractPlSqlObjectDeclarationsFromSql(String sqlContent)` | `@NonCPS` | SQL 본문에서 모든 `PACKAGE` / `PACKAGE BODY` / `FUNCTION` 선언(`[schema, objectType, objectName]`) 추출 | `List<Map<String, String>>` |
| `extractFilePathsFromGitDiffNameStatus(String gitDiffOutput)` | `@NonCPS` | `git diff --name-status` 출력에서 대상 `.sql` 파일 경로 목록 추출 | `List<String>` |

> `sqlFilePaths` 인자는 **단일 `String` 파일 경로**, **`Collection<String>`**, **`String[]`** 모두 받을 수 있습니다.

### 선택 옵션 (`options`)

| 키 | 타입 | 기본값 | 설명 |
| :--- | :---: | :---: | :--- |
| `includeWarnings` | `boolean` | `false` | `ATTRIBUTE: WARNING`(`PLW-*`) 항목을 결과에 포함할지 여부 |
| `failOnMissingFile` | `boolean` | `true` | 인풋 경로에 존재하지 않는 `.sql` 파일이 있을 때 `IllegalStateException` 발생 여부 (`false`면 건너뜀) |
| `failOnUnidentifiableFile` | `boolean` | `false` | `.sql` 파일에서 `PACKAGE`/`FUNCTION` 선언을 못 찾을 때 `IllegalStateException` 발생 여부 (`false`면 무시) |

### 사용 예제 및 호출 결과

#### 예제 2-1. 에러를 낸 `.sql` 파일 경로 하나만 바로 얻기 (`findErrorFile`)

**입력 파일 목록**
* `sql/pkg/pav4_aaa_spec.sql` (`CREATE OR REPLACE PACKAGE COXXX.PAV4_AAA AS ...`)
* `sql/pkg/pav4_aaa_body.sql` (`CREATE OR REPLACE PACKAGE BODY COXXX.PAV4_AAA AS ...`)
* `sql/fn/fn_calc_amt.SQL` (`CREATE OR REPLACE FUNCTION COXXX.FN_CALC_AMT ...`)

**입력 에러 문자열 (`errorMessage`)**
```text
NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 26, POSITION: 67, TEXT:PL/SQL: ORA-00904:"S"."XXXID": invalid identifier, ATTRIBUTE: ERROR, MESSAGE NUMBER: 0
```

**호출 코드**
```groovy
def mapper = load 'MapPlSqlCompileError.groovy'

List<String> files = [
    'sql/pkg/pav4_aaa_spec.sql',
    'sql/pkg/pav4_aaa_body.sql',
    'sql/fn/fn_calc_amt.SQL'
]

String errorFile = mapper.findErrorFile(files, errorMessage)
```

**호출 결과**
```groovy
'sql/pkg/pav4_aaa_body.sql'   // 입력 경로 그대로 반환 (Spec 파일과 정확히 구분됨)
```
* 에러가 없거나(`null`, `''`), `WARNING`만 있거나, 인풋 파일 목록에 매칭되는 오브젝트가 없으면 `null`을 반환합니다.

---

#### 예제 2-2. 상세 매핑 결과 조회 — 다중 에러·멀티라인·미매칭·경고 혼합 (`mapCompileErrorsToFiles`)

**입력 에러 문자열 (`errorMessage`)**
```text
NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 26, POSITION: 67, TEXT:PL/SQL: ORA-00904:"S"."XXXID": invalid identifier, ATTRIBUTE: ERROR, MESSAGE NUMBER: 0
NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 14, POSITION: 8, TEXT:PLS-00103: Encountered the symbol "END" when expecting one of the following:
   := . ( @ % ;, ATTRIBUTE: ERROR, MESSAGE NUMBER: 103
NAME: COXXX.FN_CALC_AMT, TYPE: FUNCTION, LINE: 1, POSITION: 1, TEXT:PLW-05018: unit FN_CALC_AMT omitted optional AUTHID clause; default value DEFINER used, ATTRIBUTE: WARNING, MESSAGE NUMBER: 5018
NAME: COXXX.PKG_NOT_IN_INPUT, TYPE: PACKAGE BODY, LINE: 10, POSITION: 5, TEXT:PL/SQL: ORA-00942: table or view does not exist, ATTRIBUTE: ERROR, MESSAGE NUMBER: 0
```

**호출 코드**
```groovy
def mapper = load 'MapPlSqlCompileError.groovy'

Map result = mapper.mapCompileErrorsToFiles([
    'sql/pkg/pav4_aaa_spec.sql',
    'sql/pkg/pav4_aaa_body.sql',
    'sql/fn/fn_calc_amt.SQL'
], errorMessage)
```

**호출 결과 (`result`)**
```groovy
[
  matchedFiles: [
    [
      filePath  : 'sql/pkg/pav4_aaa_body.sql',
      schema    : 'COXXX',
      objectType: 'PACKAGE BODY',
      objectName: 'PAV4_AAA',
      matchType : 'SCHEMA_TYPE_NAME',
      errors    : [
        [
          line         : 26,
          position     : 67,
          text         : 'PL/SQL: ORA-00904:"S"."XXXID": invalid identifier',
          attribute    : 'ERROR',
          messageNumber: 0
        ],
        [
          line         : 14,
          position     : 8,
          text         : 'PLS-00103: Encountered the symbol "END" when expecting one of the following:\n   := . ( @ % ;',
          attribute    : 'ERROR',
          messageNumber: 103
        ]
      ]
    ]
  ],
  unmatchedObjects: [
    [
      schema    : 'COXXX',
      objectType: 'PACKAGE BODY',
      objectName: 'PKG_NOT_IN_INPUT',
      errors    : [
        [
          line         : 10,
          position     : 5,
          text         : 'PL/SQL: ORA-00942: table or view does not exist',
          attribute    : 'ERROR',
          messageNumber: 0
        ]
      ]
    ]
  ],
  errorFilePaths: ['sql/pkg/pav4_aaa_body.sql']
]
```
> `COXXX.FN_CALC_AMT`의 `PLW-05018`은 `ATTRIBUTE: WARNING`이므로 기본값(`includeWarnings: false`)에서 제외되었습니다.  
> 경고를 포함하려면 `mapper.mapCompileErrorsToFiles(files, errorMessage, [includeWarnings: true])`로 호출합니다.

---

#### 예제 2-3. 에러 문자열 단독 파싱 (`parseCompileErrorMessages`)

**호출 코드**
```groovy
def mapper = load 'MapPlSqlCompileError.groovy'

List<Map<String, Object>> parsed = mapper.parseCompileErrorMessages(
    'NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 90, POSITION: 21, ' +
    'TEXT:PL/SQL: ORA-01747: invalid user.table.column, table.column, or column specification, ' +
    'ATTRIBUTE: ERROR, MESSAGE NUMBER: 0'
)
```

**호출 결과**
```groovy
[
  [
    schema       : 'COXXX',
    objectType   : 'PACKAGE BODY',
    objectName   : 'PAV4_AAA',
    line         : 90,
    position     : 21,
    text         : 'PL/SQL: ORA-01747: invalid user.table.column, table.column, or column specification',
    attribute    : 'ERROR',
    messageNumber: 0
  ]
]
```

---

#### 예제 2-4. SQL 본문에서 선언된 모든 오브젝트 추출 (`extractPlSqlObjectDeclarationsFromSql`)

**호출 코드**
```groovy
def mapper = load 'MapPlSqlCompileError.groovy'

String combinedSql = '''
CREATE OR REPLACE PACKAGE COXXX.PAV4_AAA AS
  PROCEDURE GET_ORDER;
END;
/
CREATE OR REPLACE PACKAGE BODY COXXX.PAV4_AAA AS
  PROCEDURE GET_ORDER IS BEGIN NULL; END;
END;
/
'''

List<Map<String, String>> decls = mapper.extractPlSqlObjectDeclarationsFromSql(combinedSql)
```

**호출 결과**
```groovy
[
  [schema: 'COXXX', objectType: 'PACKAGE',      objectName: 'PAV4_AAA'],
  [schema: 'COXXX', objectType: 'PACKAGE BODY', objectName: 'PAV4_AAA']
]
```

---

## 3. Jenkinsfile 통합 사용 예제

Git 변경분에서 배포 대상 PL/SQL 오브젝트를 파악하고, 컴파일 에러 발생 시 어떤 `.sql` 파일이 문제인지 식별하는 전형적인 파이프라인 예시입니다.

```groovy
node {
    checkout scm

    def parser = load 'ParsePlSqlFile.groovy'
    def errorMapper = load 'MapPlSqlCompileError.groovy'

    // 1. 이전 커밋 대비 변경된 .sql 파일 및 오브젝트명 추출
    String diffOutput = sh(
        script: 'git -c core.quotepath=false diff --name-status HEAD~1 HEAD',
        returnStdout: true
    )
    List<String> targetSqlFiles = parser.extractFilePathsFromGitDiffNameStatus(diffOutput)
    List<String> targetObjects = parser.extractPlSqlObjectNames(targetSqlFiles)

    echo "대상 SQL 파일: ${targetSqlFiles}"
    echo "대상 오브젝트: ${targetObjects}"

    // 2. JDBC 컴파일 프로그램 실행 (에러 시 NAME: ..., TYPE: ... 형태 문자열 반환 가정)
    String compileErrorOutput = runJdbcPlSqlCompile(targetSqlFiles)

    // 3-A. 에러 파일 경로 1건만 간단히 확인하는 경우
    String failedFile = errorMapper.findErrorFile(targetSqlFiles, compileErrorOutput)
    if (failedFile != null) {
        echo "컴파일 에러 발생 파일: ${failedFile}"
    }

    // 3-B. 여러 파일의 상세 에러 내역까지 리포팅하는 경우
    Map errorReport = errorMapper.mapCompileErrorsToFiles(targetSqlFiles, compileErrorOutput)
    if (!errorReport.errorFilePaths.isEmpty()) {
        for (int i = 0; i < errorReport.matchedFiles.size(); i++) {
            Map item = errorReport.matchedFiles.get(i)
            echo "[FAIL] ${item.filePath} (${item.objectType} ${item.objectName}) - ${item.errors.size()}건"
        }
        error "PL/SQL 컴파일 실패: ${errorReport.errorFilePaths}"
    }
}
```

---

## 4. 로컬 단위 테스트 실행 방법

로컬 환경의 Groovy(Jenkins Pipeline과 동일한 Groovy 2.4 계열 권장)로 각 테스트 스크립트를 실행할 수 있습니다. 테스트 스크립트는 Jenkins `@NonCPS` 어노테이션과 `readFile`/`fileExists` 스텝을 메모리에서 모킹하여 원본 라이브러리를 수정 없이 검증합니다.

```bash
# ParsePlSqlFile.groovy 테스트
groovy ParsePlSqlFileTest.groovy

# MapPlSqlCompileError.groovy 테스트 (64개 케이스)
groovy MapPlSqlCompileErrorTest.groovy
```

> SDKMAN으로 Groovy가 설치된 macOS 환경 예시:
> ```bash
> ~/.sdkman/candidates/groovy/current/bin/groovy ParsePlSqlFileTest.groovy
> ~/.sdkman/candidates/groovy/current/bin/groovy MapPlSqlCompileErrorTest.groovy
> ```
