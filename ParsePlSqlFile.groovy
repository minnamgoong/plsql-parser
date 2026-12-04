import com.cloudbees.groovy.cps.NonCPS
import java.io.ByteArrayOutputStream
import java.io.UnsupportedEncodingException
import java.util.ArrayList
import java.util.Collection
import java.util.LinkedHashSet
import java.util.List
import java.util.Locale
import java.util.Set
import java.util.regex.Matcher
import java.util.regex.Pattern

/**
 * Jenkins Pipeline에서 Oracle PL/SQL(.sql) 파일의 Object Name(PACKAGE, PACKAGE BODY, FUNCTION)을 추출합니다.
 *
 * 사용 예시 (Jenkinsfile):
 *   def parser = load 'ParsePlSqlFile.groovy'
 *   String objectName = parser.extractPlSqlObjectName('sql/my_package.sql')
 *   List<String> objectNames = parser.extractPlSqlObjectNames(['sql/pkg_a.sql', 'sql/fn_b.SQL'])
 *   String diffOutput = sh(script: 'git -c core.quotepath=false diff --name-status HEAD~1 HEAD', returnStdout: true)
 *   List<String> diffObjectNames = parser.extractPlSqlObjectNamesFromGitDiff(diffOutput)
 *
 * @param filePath 워크스페이스 기준 .sql 파일 경로
 * @return 추출된 Object Name (스키마명 제외), 식별 실패 시 null
 */
String extractPlSqlObjectName(String filePath) {
    if (filePath == null || filePath.trim().isEmpty()) {
        throw new IllegalArgumentException('filePath must not be null or blank')
    }

    // 구형 Jenkins(workflow-basic-steps < 2.8.1) 호환을 위해 Base64 대신 ISO-8859-1로 원본 바이트를 무손실 읽기
    String rawLatin1Content = readFile(file: filePath, encoding: 'ISO-8859-1')
    return extractPlSqlObjectNameFromRawLatin1(rawLatin1Content)
}

/**
 * git diff --name-status 출력 문자열에서 대상 .sql 파일들을 추출하고,
 * 각 파일의 PL/SQL Object Name 목록을 한 번에 반환합니다.
 *
 * @param gitDiffOutput git diff --name-status 명령의 표준 출력 문자열
 * @return 추출된 Object Name 목록 (중복 제거, 입력 순서 유지)
 * @throws IllegalStateException 대상 .sql 파일이 존재하지 않거나 Object Name을 식별할 수 없는 경우
 */
List<String> extractPlSqlObjectNamesFromGitDiff(String gitDiffOutput) {
    List<String> filePaths = extractFilePathsFromGitDiffNameStatus(gitDiffOutput)
    return extractPlSqlObjectNames(filePaths)
}

/**
 * 여러 파일 경로(Collection<String> 또는 String[])를 입력받아
 * 대상 .sql(대소문자 무관) 파일들의 PL/SQL Object Name 목록을 한 번에 반환합니다.
 *
 * 구형 Jenkins CPS 버그(JENKINS-26481) 회피를 위해 인덱스 기반 for 루프를 사용합니다.
 *
 * @param filePaths .sql 파일 경로 목록 (Collection<String> 또는 String[])
 * @return 추출된 Object Name 목록 (중복 제거, 입력 순서 유지)
 * @throws IllegalArgumentException filePaths가 Collection 또는 배열이 아닌 경우
 * @throws IllegalStateException 대상 .sql 파일이 존재하지 않거나 Object Name을 식별할 수 없는 경우
 */
List<String> extractPlSqlObjectNames(Object filePaths) {
    List<String> normalizedPaths = normalizeInputFilePaths(filePaths)
    List<String> objectNames = new ArrayList<String>()

    for (int i = 0; i < normalizedPaths.size(); i++) {
        String filePath = normalizedPaths.get(i)
        if (!fileExists(filePath)) {
            throw new IllegalStateException("PL/SQL file does not exist: ${filePath}")
        }

        String objectName = extractPlSqlObjectName(filePath)
        if (objectName == null) {
            throw new IllegalStateException("Failed to identify PL/SQL object name from file: ${filePath}")
        }

        if (!objectNames.contains(objectName)) {
            objectNames.add(objectName)
        }
    }

    return objectNames
}

/**
 * git diff --name-status 출력 문자열에서 삭제(D)를 제외한 .sql(대소문자 무관) 파일 경로 목록을 추출합니다.
 * A/M/T는 2번째 컬럼, R(이름 변경)/C(복사)는 3번째 컬럼(변경 후 경로)을 사용합니다.
 * Git 기본 설정(core.quotepath=true)의 8진수 이스케이프 경로도 UTF-8로 복원합니다.
 *
 * @param gitDiffOutput git diff --name-status 출력 문자열
 * @return 대상 .sql 파일 경로 목록 (중복 제거, 입력 순서 유지)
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
    if (filePaths instanceof Collection) {
        Collection col = (Collection) filePaths
        for (Object item : col) {
            addIfValidSqlPath(uniquePaths, item)
        }
    } else if (filePaths instanceof Object[]) {
        Object[] arr = (Object[]) filePaths
        for (int i = 0; i < arr.length; i++) {
            addIfValidSqlPath(uniquePaths, arr[i])
        }
    } else {
        throw new IllegalArgumentException('filePaths must be a Collection or an array of file paths')
    }

    result.addAll(uniquePaths)
    return result
}

@NonCPS
private void addIfValidSqlPath(Set<String> target, Object item) {
    if (item == null) {
        return
    }
    String path = item.toString().trim()
    if (!path.isEmpty() && isSqlFilePath(path)) {
        target.add(path)
    }
}

@NonCPS
private boolean isSqlFilePath(String path) {
    if (path == null || path.isEmpty()) {
        return false
    }
    return path.toLowerCase(Locale.ROOT).endsWith('.sql')
}

/**
 * Git core.quotepath=true 환경에서 출력되는 C-style 8진수 이스케이프 경로("sql/\354...")를
 * 원래 UTF-8 문자열 경로로 복원합니다.
 */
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
 * ISO-8859-1로 무손실 로드된 문자열에서 원본 바이트를 복원하여 PL/SQL Object Name을 추출합니다.
 */
@NonCPS
String extractPlSqlObjectNameFromRawLatin1(String rawLatin1Content) {
    if (rawLatin1Content == null || rawLatin1Content.isEmpty()) {
        return null
    }

    byte[] rawBytes = rawLatin1Content.getBytes('ISO-8859-1')
    return extractPlSqlObjectNameFromBytes(rawBytes)
}

/**
 * 원본 바이트 배열의 인코딩을 자동 판별하고 줄바꿈을 LF로 정규화한 뒤 Object Name을 추출합니다.
 */
@NonCPS
String extractPlSqlObjectNameFromBytes(byte[] rawBytes) {
    if (rawBytes == null || rawBytes.length == 0) {
        return null
    }

    String decodedSql = decodeBytes(rawBytes)
    return extractPlSqlObjectNameFromSql(decodedSql)
}

/**
 * 디코딩된 SQL 문자열의 줄바꿈을 LF로 정규화하고 주석을 제거한 뒤 Object Name을 추출합니다.
 */
@NonCPS
String extractPlSqlObjectNameFromSql(String sqlContent) {
    if (sqlContent == null || sqlContent.isEmpty()) {
        return null
    }

    String normalizedSql = normalizeLineEndings(sqlContent)
    String cleanedSql = stripPlSqlCommentsAndLiterals(normalizedSql)

    // CREATE [OR REPLACE] [EDITIONABLE | NONEDITIONABLE] (PACKAGE [BODY] | FUNCTION) [schema.]object_name
    // 큰따옴표 식별자 바로 앞에는 공백이 없는 구문(예: PACKAGE"MY_PKG", FUNCTION"MY_FUNC")도 허용
    Pattern objectDeclPattern = Pattern.compile(
        '(?i)\\bCREATE\\s+(?:OR\\s+REPLACE\\s+)?(?:(?:NON)?EDITIONABLE\\s+)?' +
        '(?:PACKAGE(?:\\s+BODY\\b(?!\\s+(?:AS|IS|AUTHID|SHARING|ACCESSIBLE|DEFAULT|WRAPPED)\\b))?|FUNCTION)(?:\\s+|(?="))' +
        '(?:("[^"]+"|[\\p{L}][\\p{L}\\p{N}_$#]*)\\s*\\.\\s*)?' +
        '("[^"]+"|[\\p{L}][\\p{L}\\p{N}_$#]*)'
    )

    Matcher matcher = objectDeclPattern.matcher(cleanedSql)
    if (!matcher.find()) {
        return null
    }

    String rawObjectName = matcher.group(2)
    return normalizeIdentifier(rawObjectName)
}

/**
 * 바이트 배열의 BOM 및 UTF-8 유효성 검사를 통해 인코딩을 자동 판별하여 문자열로 디코딩합니다.
 * 판별 순서: BOM(UTF-32/UTF-8/UTF-16) -> BOM 없는 UTF-16 휴리스틱 -> 엄격한 UTF-8 검증 -> MS949/EUC-KR/ISO-8859-1
 */
@NonCPS
private String decodeBytes(byte[] bytes) {
    int len = bytes.length

    // 1. BOM 검사 (4바이트 -> 3바이트 -> 2바이트 순서 준수)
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

    // 2. BOM 없는 UTF-16 감지 (NUL 바이트 분포 기반)
    String utf16Charset = detectUtf16WithoutBom(bytes)
    if (utf16Charset != null) {
        return decodeWithFallback(bytes, 0, len, [utf16Charset, 'UTF-8', 'ISO-8859-1'] as String[])
    }

    // 3. RFC 3629 기준 엄격한 UTF-8 유효성 검사 (순수 ASCII 포함)
    if (isValidUtf8(bytes)) {
        return decodeWithFallback(bytes, 0, len, ['UTF-8', 'ISO-8859-1'] as String[])
    }

    // 4. 한국어 레거시 인코딩 Fallback (MS949는 EUC-KR 상위 호환)
    return decodeWithFallback(bytes, 0, len, ['MS949', 'EUC-KR', 'ISO-8859-1'] as String[])
}

/**
 * (ASCII, 0x00) / (0x00, ASCII) 바이트 쌍 패턴으로 BOM 없는 UTF-16LE / UTF-16BE 여부를 판별합니다.
 */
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

    // UTF-16LE는 (ASCII, 0x00), UTF-16BE는 (0x00, ASCII) 쌍이 집중되며
    // 한글 '가'(U+AC00 -> 0x00 0xAC) 등 비-ASCII 문자는 ASCII 범위 검사에서 자연스럽게 제외됨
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

/**
 * 바이트 배열 전체가 RFC 3629 기준 유효한 UTF-8 시퀀스인지 검사합니다.
 */
@NonCPS
private boolean isValidUtf8(byte[] bytes) {
    int i = 0
    int len = bytes.length

    while (i < len) {
        int b0 = bytes[i] & 0xFF

        if (b0 <= 0x7F) {
            // 1-byte ASCII
            i++
        } else if (b0 >= 0xC2 && b0 <= 0xDF) {
            // 2-byte sequence
            if (i + 1 >= len) {
                return false
            }
            int b1 = bytes[i + 1] & 0xFF
            if ((b1 & 0xC0) != 0x80) {
                return false
            }
            i += 2
        } else if (b0 >= 0xE0 && b0 <= 0xEF) {
            // 3-byte sequence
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
                // UTF-16 surrogate range (U+D800..U+DFFF) 제외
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
            // 4-byte sequence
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

/**
 * CRLF(\r\n), LF(\n), 단독 CR(\r)이 섞여 있는 텍스트를 모두 LF(\n)로 통일합니다.
 */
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

/**
 * 단일 패스로 PL/SQL 블록 주석, 한 줄 주석, SQL*Plus 지시어/주석 줄, 작은따옴표 및 Q-quote 문자열 리터럴 내용을 제거합니다.
 * 큰따옴표 식별자("...")는 원형을 유지합니다.
 */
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

        // 1. 블록 주석: /* ... */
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

        // 2. 한 줄 주석: -- ...
        if (c == DASH && next == DASH) {
            i += 2
            while (i < len && sql.charAt(i) != LF) {
                i++
            }
            continue
        }

        // 3. 줄 시작 SQL*Plus 주석/지시어 라인 스킵 (짝 안 맞는 어포스트로피 등 오인 방지)
        if (atLineStart && isSqlPlusDirectiveLine(sql, i)) {
            while (i < len && sql.charAt(i) != LF) {
                i++
            }
            continue
        }

        // 4. 큰따옴표 식별자 보존: "..." (오라클 식별자는 줄바꿈을 넘길 수 없으므로 LF에서 방어 종료)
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

        // 5. Oracle 대체 인용 문자열 리터럴 내용 제거: q'[...]' / Q'!...!'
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

        // 6. 작은따옴표 문자열 리터럴 내용 제거: '...' (문자열 내 가짜 CREATE 구문 오탐지 방지)
        if (c == SQUOTE) {
            sb.append(SPACE)
            i++
            while (i < len) {
                char sc = sql.charAt(i)
                i++
                if (sc == SQUOTE) {
                    if (i < len && sql.charAt(i) == SQUOTE) {
                        // 오라클 이스케이프 작은따옴표 ('')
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

/**
 * 큰따옴표 식별자는 따옴표를 제거하고 원래 대소문자를 유지하며,
 * 일반 식별자는 오라클 규칙에 따라 대문자로 통일합니다.
 */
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
