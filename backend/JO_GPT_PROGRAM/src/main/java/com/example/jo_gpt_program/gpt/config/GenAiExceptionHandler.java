package com.example.jo_gpt_program.gpt.config;

import com.google.genai.errors.ClientException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

// Gemini(google-genai) 호출 실패를 사용자가 알아볼 수 있는 응답으로 바꾼다.
// 처리하지 않으면 500으로 /error에 넘어가고, 화면에는 원인 없이 실패만 보인다.
@Slf4j
@RestControllerAdvice
public class GenAiExceptionHandler {

    @ExceptionHandler(ClientException.class)
    public ResponseEntity<String> handleClientException(ClientException e) {
        if (e.code() == HttpStatus.TOO_MANY_REQUESTS.value()) {
            log.warn("[GenAI] 사용량 한도 초과(429)");
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body("AI 사용량 한도를 넘었습니다. 다른 모델을 고르거나 잠시 후 다시 시도해주세요.");
        }
        log.error("[GenAI] 호출 실패 code={}", e.code(), e);
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body("AI 서버 호출에 실패했습니다.");
    }
}
