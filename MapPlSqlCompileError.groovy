import com.cloudbees.groovy.cps.NonCPS
import java.io.ByteArrayOutputStream
import java.io.UnsupportedEncodingException
import java.util.ArrayList
import java.util.Collection
import java.util.LinkedHashMap
import java.util.LinkedHashSet
import java.util.List
import java.util.Locale
import java.util.Map
import java.util.Set
import java.util.regex.Matcher
import java.util.regex.Pattern

/**
 * Jenkins Pipeline에서 Oracle PL/SQL(.sql) 파일 목록과 JDBC 컴파일 에러 문자열을 대조하여
 * 어떤 오브젝트(PACKAGE, PACKAGE BODY, FUNCTION)가 에러를 냈고, 어느 .sql 파일인지 매핑합니다.
 *
 * 지원하는 에러 문자열 형식 예시:
 *   NAME: COXXX.PAV4_AAA, TYPE: PACKAGE BODY, LINE: 26, POSITION: 67, TEXT:PL/SQL: ORA-00904:"S"."XXXID": invalid identifier, ATTRIBUTE: ERROR, MESSAGE NUMBER: 0
 *
 * 사용 예시 (Jenkinsfile):
 *   def mapper = load 'MapPlSqlCompileError.groovy'
 *   // 에러를 낸 .sql 파일 경로 1건만 바로 받기 (없으면 null)
 *   String errorFile = mapper.findErrorFile(['sql/pav4_aaa_spec.sql', 'sql/pav4_aaa_body.sql'], errorMessage)
 *   // git diff --name-status --diff-filter=AM 결과 문자열(또는 .readLines() 리스트)도 그대로 전달 가능:
 *   String gitDiffFiles = sh(script: 'git diff --name-status --diff-filter=AM HEAD~1 HEAD', returnStdout: true)
 *   String diffErrorFile = mapper.findErrorFile(gitDiffFiles, errorMessage)
 *
 *   // 상세 매핑 결과(오브젝트/에러 목록 포함)가 필요한 경우:
 *   Map result = mapper.mapCompileErrorsToFiles(['sql/pav4_aaa_spec.sql', 'sql/pav4_aaa_body.sql'], errorMessage)
 *   // 단일 파일 경로 또는 git diff --name-status 결과 전달도 가능:
 *   Map singleResult = mapper.mapCompileErrorsToFiles('sql/pav4_aaa_body.sql', errorMessage)
 *   Map diffResult = mapper.mapCompileErrorsToFiles(gitDiffFiles, errorMessage)
 *
 * 반환 구조:
 *   [
 *     matchedFiles: [
 *       [
 *         filePath  : 'sql/pav4_aaa_body.sql',
 *         schema    : 'COXXX',
 *         objectType: 'PACKAGE BODY',
 *         objectName: 'PAV4_AAA',
 *         matchType : 'SCHEMA_TYPE_NAME', // 또는 'TYPE_NAME'
 *         errors    : [
 *           [
 *             line         : 26,
 *             position     : 67,
 *             text         : 'PL/SQL: ORA-00904:"S"."XXXID": invalid identifier',
 *             attribute    : 'ERROR',
 *             messageNumber: 0
 *           ]
 *         ]
 *       ]
 *     ],
 *     unmatchedObjects: [
 *       [
 *         schema    : 'COXXX',
 *         objectType: 'PACKAGE BODY',
 *         objectName: 'OTHER_PKG',
 *         errors    : [ ... ]
 *       ]
 *     ],
 *     errorFilePaths: ['sql/pav4_aaa_body.sql']
 *   ]
 */

/**
 * .sql 파일 경로(단일 String, Collection<String>, String[]) 또는
 * git diff --name-status(--diff-filter=AM 등) 출력 문자열/라인 리스트와 컴파일 에러 문자열을 받아
 * 에러를 발생시킨 .sql 파일의 입력 경로 하나만 반환합니다.
 * 매칭되는 파일이 없으면 null, 여러 파일이 매칭되면 첫 번째 에러 파일 경로를 반환합니다.
 *
 * @param sqlFilePaths .sql 파일 경로 (String, Collection<String>, String[]) 또는 git diff --name-status 출력
 * @param errorMessage JDBC 컴파일 프로그램이 반환한 에러 문자열
 * @param options 선택 옵션 (mapCompileErrorsToFiles와 동일)
 * @return 에러를 발생시킨 .sql 파일의 입력 경로, 매칭 실패 시 null
 */
String findErrorFile(Object sqlFilePaths, String errorMessage, Map<String, Object> options = null) {
    Map<String, Object> result = mapCompileErrorsToFiles(sqlFilePaths, errorMessage, options)
    return extractFirstErrorFilePath(result)
}

/**
 * git diff --name-status 출력 문자열과 컴파일 에러 문자열을 받아
 * 에러를 발생시킨 .sql 파일의 입력 경로 하나만 반환합니다.
 * 매칭되는 파일이 없으면 null, 여러 파일이 매칭되면 첫 번째 에러 파일 경로를 반환합니다.
 */
String findErrorFileFromGitDiff(String gitDiffOutput, String errorMessage, Map<String, Object> options = null) {
    Map<String, Object> result = mapCompileErrorsFromGitDiff(gitDiffOutput, errorMessage, options)
    return extractFirstErrorFilePath(result)
}

/**
 * 이미 디코딩된 SQL 본문 맵(filePath -> sqlContent)과 컴파일 에러 문자열을 받아
 * 에러를 발생시킨 .sql 파일의 입력 경로 하나만 반환합니다.
 * 매칭되는 파일이 없으면 null, 여러 파일이 매칭되면 첫 번째 에러 파일 경로를 반환합니다.
 */
@NonCPS
String findErrorFileFromSqlContents(
    Map<String, String> filePathToSqlContent,
    String errorMessage,
    Map<String, Object> options = null
) {
    Map<String, Object> result = mapCompileErrorsToSqlContents(filePathToSqlContent, errorMessage, options)
    return extractFirstErrorFilePath(result)
}

@NonCPS
private String extractFirstErrorFilePath(Map<String, Object> mappingResult) {
    if (mappingResult == null) {
        return null
    }
    List<String> errorFilePaths = (List<String>) mappingResult.get('errorFilePaths')
    if (errorFilePaths == null || errorFilePaths.isEmpty()) {
        return null
    }
    return errorFilePaths.get(0)
}

/**
 * .sql 파일 경로(단일 String, Collection<String>, String[]) 또는
 * git diff --name-status(--diff-filter=AM 등) 출력 문자열/라인 리스트와 컴파일 에러 문자열을 받아
 * 에러를 발생시킨 오브젝트와 대응되는 .sql 파일 매핑 결과를 반환합니다.
 *
 * 구형 Jenkins CPS 버그(JENKINS-26481) 회피를 위해 인덱스 기반 for 루프를 사용합니다.
 *
 * @param sqlFilePaths .sql 파일 경로 (String, Collection<String>, String[]) 또는 git diff --name-status 출력
 * @param errorMessage JDBC 컴파일 프로그램이 반환한 에러 문자열
 * @param options 선택 옵션:
 *                - includeWarnings (boolean, 기본값 false): ATTRIBUTE가 WARNING인 항목 포함 여부
 *                - failOnMissingFile (boolean, 기본값 true): 존재하지 않는 .sql 파일 시 예외 발생 여부
 *                - failOnUnidentifiableFile (boolean, 기본값 false): 오브젝트 선언을 찾지 못한 .sql 파일 시 예외 발생 여부
 * @return 매핑 결과 Map (matchedFiles, unmatchedObjects, errorFilePaths)
 */
Map<String, Object> mapCompileErrorsToFiles(Object sqlFilePaths, String errorMessage, Map<String, Object> options = null) {
    List<String> normalizedPaths = normalizeInputFilePaths(sqlFilePaths)
    boolean failOnMissingFile = getBooleanOption(options, 'failOnMissingFile', true)
    Map<String, String> filePathToRawLatin1 = new LinkedHashMap<String, String>()

    for (int i = 0; i < normalizedPaths.size(); i++) {
        String filePath = normalizedPaths.get(i)
        if (!fileExists(filePath)) {
            if (failOnMissingFile) {
                throw new IllegalStateException("PL/SQL file does not exist: ${filePath}")
            }
            continue
        }

        // 구형 Jenkins(workflow-basic-steps < 2.8.1) 호환을 위해 ISO-8859-1로 원본 바이트를 무손실 읽기
        String rawLatin1Content = readFile(file: filePath, encoding: 'ISO-8859-1')
        filePathToRawLatin1.put(filePath, rawLatin1Content)
    }

    return mapCompileErrorsToRawLatin1Contents(filePathToRawLatin1, errorMessage, options)
}

/**
 * git diff --name-status 출력 문자열과 컴파일 에러 문자열을 받아
 * 변경된 .sql 파일 중 어떤 파일이 에러를 냈는지 매핑합니다.
 */
Map<String, Object> mapCompileErrorsFromGitDiff(String gitDiffOutput, String errorMessage, Map<String, Object> options = null) {
    List<String> filePaths = extractFilePathsFromGitDiffNameStatus(gitDiffOutput)
    return mapCompileErrorsToFiles(filePaths, errorMessage, options)
}

/**
 * ISO-8859-1 무손실 로드 문자열 맵(filePath -> rawLatin1Content)과 에러 문자열을 매핑합니다.
 */
@NonCPS
Map<String, Object> mapCompileErrorsToRawLatin1Contents(
    Map<String, String> filePathToRawLatin1,
    String errorMessage,
    Map<String, Object> options = null
) {
    Map<String, String> decodedContents = new LinkedHashMap<String, String>()
    if (filePathToRawLatin1 != null) {
        for (Map.Entry<String, String> entry : filePathToRawLatin1.entrySet()) {
            String rawLatin1 = entry.getValue()
            String decoded = (rawLatin1 == null || rawLatin1.isEmpty())
                ? ''
                : decodeBytes(rawLatin1.getBytes('ISO-8859-1'))
            decodedContents.put(entry.getKey(), decoded)
        }
    }
    return mapCompileErrorsToSqlContents(decodedContents, errorMessage, options)
}

/**
 * 이미 디코딩된 SQL 본문 맵(filePath -> sqlContent)과 컴파일 에러 문자열을 대조하여
 * 에러 오브젝트와 .sql 파일 매핑 결과를 반환합니다.
 */
@NonCPS
Map<String, Object> mapCompileErrorsToSqlContents(
    Map<String, String> filePathToSqlContent,
    String errorMessage,
    Map<String, Object> options = null
) {
    boolean failOnUnidentifiableFile = getBooleanOption(options, 'failOnUnidentifiableFile', false)
    List<Map<String, String>> fileDeclarations = new ArrayList<Map<String, String>>()

    if (filePathToSqlContent != null) {
        for (Map.Entry<String, String> entry : filePathToSqlContent.entrySet()) {
            String filePath = entry.getKey()
            String sqlContent = entry.getValue()
            List<Map<String, String>> decls = extractPlSqlObjectDeclarationsFromSql(sqlContent)
            if (decls.isEmpty()) {
                if (failOnUnidentifiableFile) {
                    throw new IllegalStateException("Failed to identify PL/SQL object declaration from file: ${filePath}")
                }
                continue
            }

            for (int i = 0; i < decls.size(); i++) {
                Map<String, String> decl = decls.get(i)
                Map<String, String> fileDecl = new LinkedHashMap<String, String>()
                fileDecl.put('filePath', filePath)
                fileDecl.put('schema', decl.get('schema'))
                fileDecl.put('objectType', decl.get('objectType'))
                fileDecl.put('objectName', decl.get('objectName'))
                fileDeclarations.add(fileDecl)
            }
        }
    }

    List<Map<String, Object>> parsedErrors = parseCompileErrorMessages(errorMessage, options)
    return matchParsedErrorsToFileDeclarations(fileDeclarations, parsedErrors)
}

/**
 * JDBC 컴파일 에러 문자열을 파싱하여 구조화된 에러 엔트리 목록을 반환합니다.
 *
 * 지원 포맷:
 *   NAME: [SCHEMA.]OBJECT_NAME, TYPE: OBJECT_TYPE, LINE: N, POSITION: N, TEXT:..., ATTRIBUTE: ERROR|WARNING, MESSAGE NUMBER: N
 *
 * TEXT 내부에 쉼표(,), 콜론(:), 줄바꿈(\n)이 포함되어 있거나 TEXT: 뒤에 공백이 없어도 안전하게 파싱합니다.
 */
@NonCPS
List<Map<String, Object>> parseCompileErrorMessages(String errorMessage, Map<String, Object> options = null) {
    List<Map<String, Object>> entries = new ArrayList<Map<String, Object>>()
    if (errorMessage == null || errorMessage.trim().isEmpty()) {
        return entries
    }

    boolean includeWarnings = getBooleanOption(options, 'includeWarnings', false)
    String normalized = normalizeLineEndings(errorMessage)

    // 필드 경계 기반 정규식 (TEXT 내부 쉼표/줄바꿈 허용, MESSAGE NUMBER / MESSAGE_NUMBER 모두 지원)
    Pattern entryPattern = Pattern.compile(
        '(?is)(?<![\\p{L}\\p{N}_$#])NAME\\s*:\\s*([^,\\r\\n]+?)\\s*,\\s*' +
        'TYPE\\s*:\\s*([^,\\r\\n]+?)\\s*,\\s*' +
        'LINE\\s*:\\s*(-?\\d+)\\s*,\\s*' +
        'POSITION\\s*:\\s*(-?\\d+)\\s*,\\s*' +
        'TEXT\\s*:\\s*(.*?)\\s*,\\s*' +
        'ATTRIBUTE\\s*:\\s*([^,\\r\\n]+?)\\s*,\\s*' +
        'MESSAGE[\\s_]+NUMBER\\s*:\\s*(-?\\d+)'
    )

    // 깨진 앞 레코드가 다음 정상 레코드의 ATTRIBUTE까지 삼키는 현상을 방어하기 위한 내부 경계 패턴
    Pattern nestedRecordStartPattern = Pattern.compile(
        '(?is)(?:^|\\n)[ \\t]*NAME\\s*:\\s*[^,\\r\\n]+\\s*,\\s*TYPE\\s*:'
    )

    Matcher matcher = entryPattern.matcher(normalized)
    int searchFrom = 0

    while (searchFrom < normalized.length() && matcher.find(searchFrom)) {
        String rawText = matcher.group(5)
        if (rawText != null && !rawText.isEmpty()) {
            Matcher nestedMatcher = nestedRecordStartPattern.matcher(rawText)
            if (nestedMatcher.find()) {
                // 앞 레코드가 비정상 종료된 경우, 내부에서 발견된 다음 NAME: 위치부터 재탐색
                int nextStart = matcher.start(5) + nestedMatcher.start()
                if (nextStart > searchFrom) {
                    searchFrom = nextStart
                    continue
                }
            }
        }

        searchFrom = matcher.end()

        String attribute = normalizeAttribute(matcher.group(6))
        if (!includeWarnings && 'WARNING'.equals(attribute)) {
            continue
        }

        Map<String, String> qualifiedName = parseQualifiedObjectName(matcher.group(1))
        String objectName = qualifiedName.get('objectName')
        if (objectName == null || objectName.isEmpty()) {
            continue
        }

        String objectType = normalizeObjectType(matcher.group(2))
        Integer line = parseIntegerSafe(matcher.group(3))
        Integer position = parseIntegerSafe(matcher.group(4))
        Integer messageNumber = parseIntegerSafe(matcher.group(7))

        Map<String, Object> entry = new LinkedHashMap<String, Object>()
        entry.put('schema', qualifiedName.get('schema'))
        entry.put('objectType', objectType)
        entry.put('objectName', objectName)
        entry.put('line', line)
        entry.put('position', position)
        entry.put('text', rawText == null ? '' : rawText.trim())
        entry.put('attribute', attribute)
        entry.put('messageNumber', messageNumber)
        entries.add(entry)
    }

    return entries
}

/**
 * 디코딩된 SQL 본문에서 선언된 모든 PACKAGE, PACKAGE BODY, FUNCTION의
 * [schema, objectType, objectName] 목록을 추출합니다.
 * 한 .sql 파일 안에 PACKAGE(Spec)와 PACKAGE BODY가 함께 선언된 경우도 모두 추출합니다.
 */
@NonCPS
List<Map<String, String>> extractPlSqlObjectDeclarationsFromSql(String sqlContent) {
    List<Map<String, String>> declarations = new ArrayList<Map<String, String>>()
    if (sqlContent == null || sqlContent.isEmpty()) {
        return declarations
    }

    String normalizedSql = normalizeLineEndings(sqlContent)
    String cleanedSql = stripPlSqlCommentsAndLiterals(normalizedSql)

    // CREATE [OR REPLACE] [EDITIONABLE | NONEDITIONABLE] (PACKAGE [BODY] | FUNCTION) [schema.]object_name
    // 패키지명/스키마명이 BODY인 예외(CREATE PACKAGE BODY AS / CREATE PACKAGE BODY.PKG AS) 방어 포함
    Pattern objectDeclPattern = Pattern.compile(
        '(?i)\\bCREATE\\s+(?:OR\\s+REPLACE\\s+)?(?:(?:NON)?EDITIONABLE\\s+)?' +
        '(PACKAGE(?:\\s+BODY\\b(?!\\s*(?:\\.|(?:AS|IS|AUTHID|SHARING|ACCESSIBLE|DEFAULT|WRAPPED)\\b)))?|FUNCTION)(?:\\s+|(?="))' +
        '(?:("[^"]+"|[\\p{L}][\\p{L}\\p{N}_$#]*)\\s*\\.\\s*)?' +
        '("[^"]+"|[\\p{L}][\\p{L}\\p{N}_$#]*)'
    )

    Set<String> seenKeys = new LinkedHashSet<String>()
    Matcher matcher = objectDeclPattern.matcher(cleanedSql)

    while (matcher.find()) {
        String objectType = normalizeObjectType(matcher.group(1))
        String schema = normalizeIdentifier(matcher.group(2))
        String objectName = normalizeIdentifier(matcher.group(3))
        if (objectName == null || objectName.isEmpty()) {
            continue
        }

        String dedupKey = buildDeclarationKey(schema, objectType, objectName)
        if (seenKeys.contains(dedupKey)) {
            continue
        }
        seenKeys.add(dedupKey)

        Map<String, String> decl = new LinkedHashMap<String, String>()
        decl.put('schema', schema)
        decl.put('objectType', objectType)
        decl.put('objectName', objectName)
        declarations.add(decl)
    }

    return declarations
}

@NonCPS
private Map<String, Object> matchParsedErrorsToFileDeclarations(
    List<Map<String, String>> fileDeclarations,
    List<Map<String, Object>> parsedErrors
) {
    // 1. 파싱된 에러를 (schema, objectType, objectName) 단위로 그룹핑 (등장 순서 유지)
    Map<String, Map<String, Object>> groupedErrors = new LinkedHashMap<String, Map<String, Object>>()
    for (int i = 0; i < parsedErrors.size(); i++) {
        Map<String, Object> err = parsedErrors.get(i)
        String schema = (String) err.get('schema')
        String objectType = (String) err.get('objectType')
        String objectName = (String) err.get('objectName')
        String key = buildDeclarationKey(schema, objectType, objectName)

        Map<String, Object> group = groupedErrors.get(key)
        if (group == null) {
            group = new LinkedHashMap<String, Object>()
            group.put('schema', schema)
            group.put('objectType', objectType)
            group.put('objectName', objectName)
            group.put('errors', new ArrayList<Map<String, Object>>())
            groupedErrors.put(key, group)
        }

        Map<String, Object> detail = new LinkedHashMap<String, Object>()
        detail.put('line', err.get('line'))
        detail.put('position', err.get('position'))
        detail.put('text', err.get('text'))
        detail.put('attribute', err.get('attribute'))
        detail.put('messageNumber', err.get('messageNumber'))

        List<Map<String, Object>> errList = (List<Map<String, Object>>) group.get('errors')
        errList.add(detail)
    }

    // 2. 각 에러 오브젝트 그룹을 파일 선언 목록과 대조
    List<Map<String, Object>> matchedFiles = new ArrayList<Map<String, Object>>()
    List<Map<String, Object>> unmatchedObjects = new ArrayList<Map<String, Object>>()
    Set<String> errorFilePathSet = new LinkedHashSet<String>()

    for (Map<String, Object> group : groupedErrors.values()) {
        String errSchema = (String) group.get('schema')
        String errType = (String) group.get('objectType')
        String errName = (String) group.get('objectName')
        List<Map<String, Object>> errDetails = (List<Map<String, Object>>) group.get('errors')

        List<Map<String, String>> exactSchemaMatches = new ArrayList<Map<String, String>>()
        List<Map<String, String>> typeAndNameMatches = new ArrayList<Map<String, String>>()

        for (int i = 0; i < fileDeclarations.size(); i++) {
            Map<String, String> decl = fileDeclarations.get(i)
            String declSchema = decl.get('schema')
            String declType = decl.get('objectType')
            String declName = decl.get('objectName')

            if (!equalsSafe(declType, errType) || !equalsSafe(declName, errName)) {
                continue
            }

            if (errSchema != null && declSchema != null) {
                if (errSchema.equals(declSchema)) {
                    exactSchemaMatches.add(decl)
                }
                // 파일과 에러 모두 스키마가 명시되어 있는데 서로 다르면 다른 스키마 오브젝트이므로 제외
            } else {
                // 파일 또는 에러 중 한쪽 이상에 스키마가 생략된 경우 (TYPE + NAME 매칭)
                typeAndNameMatches.add(decl)
            }
        }

        List<Map<String, String>> chosenMatches = !exactSchemaMatches.isEmpty() ? exactSchemaMatches : typeAndNameMatches
        String matchType = !exactSchemaMatches.isEmpty() ? 'SCHEMA_TYPE_NAME' : 'TYPE_NAME'

        if (chosenMatches.isEmpty()) {
            unmatchedObjects.add(group)
        } else {
            for (int i = 0; i < chosenMatches.size(); i++) {
                Map<String, String> decl = chosenMatches.get(i)
                String filePath = decl.get('filePath')
                String resolvedSchema = (errSchema != null) ? errSchema : decl.get('schema')

                Map<String, Object> matched = new LinkedHashMap<String, Object>()
                matched.put('filePath', filePath)
                matched.put('schema', resolvedSchema)
                matched.put('objectType', errType)
                matched.put('objectName', errName)
                matched.put('matchType', matchType)
                matched.put('errors', copyErrorDetails(errDetails))
                matchedFiles.add(matched)
                errorFilePathSet.add(filePath)
            }
        }
    }

    List<String> errorFilePaths = new ArrayList<String>()
    errorFilePaths.addAll(errorFilePathSet)

    Map<String, Object> result = new LinkedHashMap<String, Object>()
    result.put('matchedFiles', matchedFiles)
    result.put('unmatchedObjects', unmatchedObjects)
    result.put('errorFilePaths', errorFilePaths)
    return result
}

@NonCPS
private List<Map<String, Object>> copyErrorDetails(List<Map<String, Object>> source) {
    List<Map<String, Object>> copy = new ArrayList<Map<String, Object>>(source.size())
    for (int i = 0; i < source.size(); i++) {
        copy.add(new LinkedHashMap<String, Object>(source.get(i)))
    }
    return copy
}

/**
 * "COXXX.PAV4_AAA", "\"CoXxx\".\"Pav4_Aaa\"", "PAV4_AAA" 등의 식별자를
 * [schema, objectName]으로 분리 및 정규화합니다.
 */
@NonCPS
private Map<String, String> parseQualifiedObjectName(String rawQualifiedName) {
    Map<String, String> result = new LinkedHashMap<String, String>()
    result.put('schema', null)
    result.put('objectName', null)

    if (rawQualifiedName == null || rawQualifiedName.trim().isEmpty()) {
        return result
    }

    String trimmed = rawQualifiedName.trim()
    final char DQUOTE = (char) '"'
    final char DOT = (char) '.'

    boolean inQuotes = false
    int dotIndex = -1
    int len = trimmed.length()

    for (int i = 0; i < len; i++) {
        char c = trimmed.charAt(i)
        if (c == DQUOTE) {
            inQuotes = !inQuotes
        } else if (c == DOT && !inQuotes) {
            dotIndex = i
        }
    }

    if (dotIndex > 0 && dotIndex < len - 1) {
        String rawSchema = trimmed.substring(0, dotIndex)
        String rawObject = trimmed.substring(dotIndex + 1)
        result.put('schema', normalizeIdentifier(rawSchema))
        result.put('objectName', normalizeIdentifier(rawObject))
    } else {
        result.put('objectName', normalizeIdentifier(trimmed))
    }

    return result
}

@NonCPS
private String normalizeObjectType(String rawType) {
    if (rawType == null) {
        return null
    }
    return rawType.trim().replaceAll('\\s+', ' ').toUpperCase(Locale.ROOT)
}

@NonCPS
private String normalizeAttribute(String rawAttribute) {
    if (rawAttribute == null) {
        return 'ERROR'
    }
    String normalized = rawAttribute.trim().toUpperCase(Locale.ROOT)
    return normalized.isEmpty() ? 'ERROR' : normalized
}

@NonCPS
private String buildDeclarationKey(String schema, String objectType, String objectName) {
    return (schema == null ? '' : schema) + '|' + (objectType == null ? '' : objectType) + '|' + (objectName == null ? '' : objectName)
}

@NonCPS
private boolean equalsSafe(String a, String b) {
    if (a == null) {
        return b == null
    }
    return a.equals(b)
}

@NonCPS
private Integer parseIntegerSafe(String rawNumber) {
    if (rawNumber == null || rawNumber.trim().isEmpty()) {
        return null
    }
    try {
        return Integer.valueOf(rawNumber.trim())
    } catch (NumberFormatException ignored) {
        return null
    }
}

@NonCPS
private boolean getBooleanOption(Map<String, Object> options, String key, boolean defaultValue) {
    if (options == null || !options.containsKey(key)) {
        return defaultValue
    }
    Object val = options.get(key)
    if (val == null) {
        return defaultValue
    }
    if (val instanceof Boolean) {
        return ((Boolean) val).booleanValue()
    }
    return Boolean.parseBoolean(val.toString())
}

/**
 * git diff --name-status 출력 문자열에서 삭제(D)를 제외한 .sql(대소문자 무관) 파일 경로 목록을 추출합니다.
 */
@NonCPS
List<String> extractFilePathsFromGitDiffNameStatus(String gitDiffOutput) {
    List<String> result = new ArrayList<String>()
    if (gitDiffOutput == null || gitDiffOutput.trim().isEmpty()) {
        return result
    }

    String normalized = normalizeLineEndings(gitDiffOutput)
    String[] lines = normalized.split('\n', -1)
    Set<String> uniquePaths = new LinkedHashSet<String>()

    for (int i = 0; i < lines.length; i++) {
        String line = lines[i]
        if (line == null || line.trim().isEmpty()) {
            continue
        }

        String[] cols = line.split('\t', -1)
        if (cols.length < 2) {
            continue
        }

        String status = cols[0].trim().toUpperCase(Locale.ROOT)
        if (status.isEmpty() || status.startsWith('D')) {
            continue
        }

        String rawPath = null
        if (status.startsWith('R') || status.startsWith('C')) {
            if (cols.length >= 3) {
                rawPath = cols[2]
            }
        } else {
            rawPath = cols[1]
        }

        if (rawPath == null || rawPath.trim().isEmpty()) {
            continue
        }

        String path = unescapeGitQuotedPath(rawPath.trim())
        if (isSqlFilePath(path)) {
            uniquePaths.add(path)
        }
    }

    result.addAll(uniquePaths)
    return result
}

@NonCPS
private List<String> normalizeInputFilePaths(Object filePaths) {
    List<String> result = new ArrayList<String>()
    if (filePaths == null) {
        return result
    }

    Set<String> uniquePaths = new LinkedHashSet<String>()
    if (filePaths instanceof CharSequence) {
        addPathsFromInputItem(uniquePaths, filePaths)
    } else if (filePaths instanceof Collection) {
        Collection col = (Collection) filePaths
        for (Object item : col) {
            addPathsFromInputItem(uniquePaths, item)
        }
    } else if (filePaths instanceof Object[]) {
        Object[] arr = (Object[]) filePaths
        for (int i = 0; i < arr.length; i++) {
            addPathsFromInputItem(uniquePaths, arr[i])
        }
    } else {
        throw new IllegalArgumentException('sqlFilePaths must be a String, Collection, or array of file paths')
    }

    result.addAll(uniquePaths)
    return result
}

@NonCPS
private void addPathsFromInputItem(Set<String> target, Object item) {
    if (item == null) {
        return
    }
    String raw = normalizeLineEndings(item.toString())
    if (raw.trim().isEmpty()) {
        return
    }

    String[] lines = raw.split('\n', -1)
    for (int i = 0; i < lines.length; i++) {
        String line = lines[i]
        if (line == null || line.trim().isEmpty()) {
            continue
        }

        String path = extractPathFromSingleInputLine(line)
        if (path != null && !path.isEmpty() && isSqlFilePath(path)) {
            target.add(path)
        }
    }
}

@NonCPS
private String extractPathFromSingleInputLine(String line) {
    if (line.indexOf('\t') >= 0) {
        String[] cols = line.split('\t', -1)
        if (cols.length >= 2) {
            String status = cols[0].trim().toUpperCase(Locale.ROOT)
            if (isGitDiffStatusCode(status)) {
                if (status.startsWith('D')) {
                    return null
                }
                String rawPath = null
                if (status.startsWith('R') || status.startsWith('C')) {
                    if (cols.length >= 3) {
                        rawPath = cols[2]
                    }
                } else {
                    rawPath = cols[1]
                }
                if (rawPath == null || rawPath.trim().isEmpty()) {
                    return null
                }
                return unescapeGitQuotedPath(rawPath.trim())
            }
        }
    }

    return unescapeGitQuotedPath(line.trim())
}

@NonCPS
private boolean isGitDiffStatusCode(String status) {
    if (status == null || status.isEmpty()) {
        return false
    }
    // Git --name-status 코드: A, M, D, T, U, X, B, R[000-100], C[000-100]
    return Pattern.matches('^(?:[AMDTUXB]|[RC]\\d{0,3})$', status)
}

@NonCPS
private boolean isSqlFilePath(String path) {
    if (path == null || path.isEmpty()) {
        return false
    }
    return path.toLowerCase(Locale.ROOT).endsWith('.sql')
}

@NonCPS
private String unescapeGitQuotedPath(String rawPath) {
    if (rawPath == null || rawPath.length() < 2) {
        return rawPath
    }

    final char DQUOTE = (char) '"'
    final char BSLASH = (char) '\\'
    final char ZERO = (char) '0'

    if (rawPath.charAt(0) != DQUOTE || rawPath.charAt(rawPath.length() - 1) != DQUOTE) {
        return rawPath
    }

    String inner = rawPath.substring(1, rawPath.length() - 1)
    ByteArrayOutputStream baos = new ByteArrayOutputStream(inner.length())
    int len = inner.length()
    int i = 0

    while (i < len) {
        char c = inner.charAt(i)
        if (c == BSLASH && i + 1 < len) {
            char next = inner.charAt(i + 1)
            if (i + 3 < len && isOctalDigit(next) && isOctalDigit(inner.charAt(i + 2)) && isOctalDigit(inner.charAt(i + 3))) {
                int val = ((next - ZERO) << 6) |
                          ((inner.charAt(i + 2) - ZERO) << 3) |
                          (inner.charAt(i + 3) - ZERO)
                baos.write(val & 0xFF)
                i += 4
                continue
            }
            if (next == ((char) 'n')) { baos.write(0x0A); i += 2; continue }
            if (next == ((char) 'r')) { baos.write(0x0D); i += 2; continue }
            if (next == ((char) 't')) { baos.write(0x09); i += 2; continue }
            if (next == ((char) 'b')) { baos.write(0x08); i += 2; continue }
            if (next == ((char) 'f')) { baos.write(0x0C); i += 2; continue }
            if (next == ((char) 'a')) { baos.write(0x07); i += 2; continue }
            if (next == ((char) 'v')) { baos.write(0x0B); i += 2; continue }
            if (next == BSLASH) { baos.write((int) BSLASH); i += 2; continue }
            if (next == DQUOTE) { baos.write((int) DQUOTE); i += 2; continue }
        }
        byte[] utf8Bytes = String.valueOf(c).getBytes('UTF-8')
        baos.write(utf8Bytes, 0, utf8Bytes.length)
        i++
    }

    return new String(baos.toByteArray(), 'UTF-8')
}

@NonCPS
private boolean isOctalDigit(char c) {
    return c >= ((char) '0') && c <= ((char) '7')
}

/**
 * 바이트 배열의 BOM 및 UTF-8 유효성 검사를 통해 인코딩을 자동 판별하여 문자열로 디코딩합니다.
 */
@NonCPS
private String decodeBytes(byte[] bytes) {
    int len = bytes.length

    if (len >= 4) {
        int b0 = bytes[0] & 0xFF
        int b1 = bytes[1] & 0xFF
        int b2 = bytes[2] & 0xFF
        int b3 = bytes[3] & 0xFF
        if (b0 == 0x00 && b1 == 0x00 && b2 == 0xFE && b3 == 0xFF) {
            return decodeWithFallback(bytes, 4, len - 4, ['UTF-32BE', 'UTF-8', 'ISO-8859-1'] as String[])
        }
        if (b0 == 0xFF && b1 == 0xFE && b2 == 0x00 && b3 == 0x00) {
            return decodeWithFallback(bytes, 4, len - 4, ['UTF-32LE', 'UTF-8', 'ISO-8859-1'] as String[])
        }
    }
    if (len >= 3) {
        int b0 = bytes[0] & 0xFF
        int b1 = bytes[1] & 0xFF
        int b2 = bytes[2] & 0xFF
        if (b0 == 0xEF && b1 == 0xBB && b2 == 0xBF) {
            return decodeWithFallback(bytes, 3, len - 3, ['UTF-8', 'ISO-8859-1'] as String[])
        }
    }
    if (len >= 2) {
        int b0 = bytes[0] & 0xFF
        int b1 = bytes[1] & 0xFF
        if (b0 == 0xFE && b1 == 0xFF) {
            return decodeWithFallback(bytes, 2, len - 2, ['UTF-16BE', 'UTF-8', 'ISO-8859-1'] as String[])
        }
        if (b0 == 0xFF && b1 == 0xFE) {
            return decodeWithFallback(bytes, 2, len - 2, ['UTF-16LE', 'UTF-8', 'ISO-8859-1'] as String[])
        }
    }

    String utf16Charset = detectUtf16WithoutBom(bytes)
    if (utf16Charset != null) {
        return decodeWithFallback(bytes, 0, len, [utf16Charset, 'UTF-8', 'ISO-8859-1'] as String[])
    }

    if (isValidUtf8(bytes)) {
        return decodeWithFallback(bytes, 0, len, ['UTF-8', 'ISO-8859-1'] as String[])
    }

    return decodeWithFallback(bytes, 0, len, ['MS949', 'EUC-KR', 'ISO-8859-1'] as String[])
}

@NonCPS
private String detectUtf16WithoutBom(byte[] bytes) {
    int sampleLen = Math.min(bytes.length, 4096)
    if (sampleLen < 4 || (bytes.length % 2) != 0) {
        return null
    }

    int leAsciiPairs = 0
    int beAsciiPairs = 0
    int pairs = sampleLen.intdiv(2) as int

    for (int i = 0; i < pairs * 2; i += 2) {
        int b0 = bytes[i] & 0xFF
        int b1 = bytes[i + 1] & 0xFF
        if (b1 == 0 && isPrintableOrWhitespaceAscii(b0)) {
            leAsciiPairs++
        } else if (b0 == 0 && isPrintableOrWhitespaceAscii(b1)) {
            beAsciiPairs++
        }
    }

    if (leAsciiPairs == 0 && beAsciiPairs == 0) {
        return null
    }

    if (leAsciiPairs >= 2 && leAsciiPairs >= beAsciiPairs * 4) {
        return 'UTF-16LE'
    }
    if (beAsciiPairs >= 2 && beAsciiPairs >= leAsciiPairs * 4) {
        return 'UTF-16BE'
    }
    return null
}

@NonCPS
private boolean isPrintableOrWhitespaceAscii(int b) {
    return b == 0x09 || b == 0x0A || b == 0x0D || (b >= 0x20 && b <= 0x7E)
}

@NonCPS
private boolean isValidUtf8(byte[] bytes) {
    int i = 0
    int len = bytes.length

    while (i < len) {
        int b0 = bytes[i] & 0xFF

        if (b0 <= 0x7F) {
            i++
        } else if (b0 >= 0xC2 && b0 <= 0xDF) {
            if (i + 1 >= len) {
                return false
            }
            int b1 = bytes[i + 1] & 0xFF
            if ((b1 & 0xC0) != 0x80) {
                return false
            }
            i += 2
        } else if (b0 >= 0xE0 && b0 <= 0xEF) {
            if (i + 2 >= len) {
                return false
            }
            int b1 = bytes[i + 1] & 0xFF
            int b2 = bytes[i + 2] & 0xFF
            if ((b2 & 0xC0) != 0x80) {
                return false
            }
            if (b0 == 0xE0) {
                if (b1 < 0xA0 || b1 > 0xBF) {
                    return false
                }
            } else if (b0 == 0xED) {
                if (b1 < 0x80 || b1 > 0x9F) {
                    return false
                }
            } else {
                if ((b1 & 0xC0) != 0x80) {
                    return false
                }
            }
            i += 3
        } else if (b0 >= 0xF0 && b0 <= 0xF4) {
            if (i + 3 >= len) {
                return false
            }
            int b1 = bytes[i + 1] & 0xFF
            int b2 = bytes[i + 2] & 0xFF
            int b3 = bytes[i + 3] & 0xFF
            if ((b2 & 0xC0) != 0x80 || (b3 & 0xC0) != 0x80) {
                return false
            }
            if (b0 == 0xF0) {
                if (b1 < 0x90 || b1 > 0xBF) {
                    return false
                }
            } else if (b0 == 0xF4) {
                if (b1 < 0x80 || b1 > 0x8F) {
                    return false
                }
            } else {
                if ((b1 & 0xC0) != 0x80) {
                    return false
                }
            }
            i += 4
        } else {
            return false
        }
    }

    return true
}

@NonCPS
private String decodeWithFallback(byte[] bytes, int offset, int length, String[] charsets) {
    for (String charset : charsets) {
        try {
            return new String(bytes, offset, length, charset)
        } catch (UnsupportedEncodingException ignored) {
            // 다음 후보 인코딩으로 폴백
        }
    }
    return new String(bytes, offset, length)
}

@NonCPS
private String normalizeLineEndings(String text) {
    if (text == null || text.isEmpty()) {
        return text
    }
    if (text.indexOf('\r') < 0) {
        return text
    }
    return text.replace('\r\n', '\n').replace('\r', '\n')
}

@NonCPS
private String stripPlSqlCommentsAndLiterals(String sql) {
    final char NUL = (char) 0
    final char SLASH = (char) '/'
    final char STAR = (char) '*'
    final char DASH = (char) '-'
    final char LF = (char) '\n'
    final char SPACE = (char) ' '
    final char TAB = (char) '\t'
    final char DQUOTE = (char) '"'
    final char SQUOTE = (char) '\''
    final char LOWER_Q = (char) 'q'
    final char UPPER_Q = (char) 'Q'

    int len = sql.length()
    StringBuilder sb = new StringBuilder(len)
    int i = 0
    boolean atLineStart = true

    while (i < len) {
        char c = sql.charAt(i)
        char next = (i + 1 < len) ? sql.charAt(i + 1) : NUL

        if (c == SLASH && next == STAR) {
            sb.append(SPACE)
            i += 2
            while (i + 1 < len && !(sql.charAt(i) == STAR && sql.charAt(i + 1) == SLASH)) {
                i++
            }
            i = (i + 1 < len) ? (i + 2) : len
            atLineStart = false
            continue
        }

        if (c == DASH && next == DASH) {
            i += 2
            while (i < len && sql.charAt(i) != LF) {
                i++
            }
            continue
        }

        if (atLineStart && isSqlPlusDirectiveLine(sql, i)) {
            while (i < len && sql.charAt(i) != LF) {
                i++
            }
            continue
        }

        if (c == DQUOTE) {
            sb.append(c)
            i++
            while (i < len) {
                char qc = sql.charAt(i)
                if (qc == LF) {
                    break
                }
                sb.append(qc)
                i++
                if (qc == DQUOTE) {
                    break
                }
            }
            atLineStart = false
            continue
        }

        if ((c == LOWER_Q || c == UPPER_Q) && next == SQUOTE && (i + 2 < len) && isQQuoteBoundary(sql, i)) {
            char openDelim = sql.charAt(i + 2)
            char closeDelim = getClosingQQuoteDelimiter(openDelim)
            sb.append(SPACE)
            i += 3
            boolean closed = false
            while (i + 1 < len) {
                if (sql.charAt(i) == closeDelim && sql.charAt(i + 1) == SQUOTE) {
                    i += 2
                    closed = true
                    break
                }
                i++
            }
            if (!closed) {
                i = len
            }
            atLineStart = false
            continue
        }

        if (c == SQUOTE) {
            sb.append(SPACE)
            i++
            while (i < len) {
                char sc = sql.charAt(i)
                i++
                if (sc == SQUOTE) {
                    if (i < len && sql.charAt(i) == SQUOTE) {
                        i++
                    } else {
                        break
                    }
                }
            }
            atLineStart = false
            continue
        }

        sb.append(c)
        if (c == LF) {
            atLineStart = true
        } else if (c != SPACE && c != TAB) {
            atLineStart = false
        }
        i++
    }

    return sb.toString()
}

@NonCPS
private boolean isQQuoteBoundary(String sql, int index) {
    if (index == 0) {
        return true
    }
    char prev = sql.charAt(index - 1)
    return !Character.isLetterOrDigit(prev) && prev != ((char) '_') && prev != ((char) '$') && prev != ((char) '#')
}

@NonCPS
private char getClosingQQuoteDelimiter(char openDelim) {
    if (openDelim == ((char) '[')) {
        return (char) ']'
    }
    if (openDelim == ((char) '(')) {
        return (char) ')'
    }
    if (openDelim == ((char) '{')) {
        return (char) '}'
    }
    if (openDelim == ((char) '<')) {
        return (char) '>'
    }
    return openDelim
}

@NonCPS
private boolean isSqlPlusDirectiveLine(String sql, int index) {
    final char SPACE = (char) ' '
    final char TAB = (char) '\t'
    int len = sql.length()
    String[] keywords = ['REMARK', 'REMAR', 'REMA', 'REM', 'PROMPT', 'SPOOL', 'DEFINE', 'TTITLE', 'BTITLE'] as String[]
    for (String keyword : keywords) {
        int kwLen = keyword.length()
        if (index + kwLen < len && sql.regionMatches(true, index, keyword, 0, kwLen)) {
            char next = sql.charAt(index + kwLen)
            if (next == SPACE || next == TAB) {
                return true
            }
        }
    }
    return false
}

@NonCPS
private String normalizeIdentifier(String rawIdentifier) {
    if (rawIdentifier == null) {
        return null
    }
    String trimmed = rawIdentifier.trim()
    if (trimmed.length() >= 2 && trimmed.startsWith('"') && trimmed.endsWith('"')) {
        return trimmed.substring(1, trimmed.length() - 1)
    }
    return trimmed.toUpperCase(Locale.ROOT)
}

return this
