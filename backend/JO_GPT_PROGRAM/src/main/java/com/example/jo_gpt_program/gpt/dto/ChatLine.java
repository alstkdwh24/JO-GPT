package com.example.jo_gpt_program.gpt.dto;

/* 대화 기억 복원용 한 줄 (키는 TSID라 시간순 정렬에 쓴다) */
public record ChatLine(Long key, String contents) {
}
