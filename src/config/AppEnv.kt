package moe.misakachan.chapssalddeok.config

import java.nio.file.Files
import java.nio.file.Path

/**
 * 설정 값 읽기. 프로세스 환경 변수를 우선하고, 없는 값은 `.env` 파일(로컬 개발용)에서 채운다.
 * 파일 위치는 `APP_ENV_FILE`로 바꿀 수 있고 기본은 실행 디렉터리의 `.env`다. 값은 로그에 남기지 않는다.
 */
object AppEnv {
    fun load(env: Map<String, String> = System.getenv()): Map<String, String> {
        val file = Path.of(env["APP_ENV_FILE"] ?: ".env")
        val fromFile = if (Files.isRegularFile(file)) parse(Files.readAllLines(file)) else emptyMap()
        return fromFile + env
    }

    /** `KEY=value` 형식. `#` 주석과 빈 줄, `export ` 접두사, 따옴표로 감싼 값을 허용한다. 줄 끝 주석은 지원하지 않는다. */
    fun parse(lines: List<String>): Map<String, String> = buildMap {
        for (raw in lines) {
            val line = raw.trim().removePrefix("export ").trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            val key = line.substring(0, eq).trim()
            var value = line.substring(eq + 1).trim()
            if (value.length >= 2 && (value.first() == '"' || value.first() == '\'') && value.last() == value.first()) {
                value = value.substring(1, value.length - 1)
            }
            put(key, value)
        }
    }
}
