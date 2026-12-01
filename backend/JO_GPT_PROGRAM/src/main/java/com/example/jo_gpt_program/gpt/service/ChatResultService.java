package com.example.jo_gpt_program.gpt.service;

import com.example.entitycom.entity.gpt.GptChat;
import com.example.jo_gpt_program.gpt.dto.SaveResultResponse;
import com.example.jo_gpt_program.gpt.repository.jpa.GptChatRepository;
import com.example.jo_gpt_program.gpt.repository.jpa.ShowChatRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.stereotype.Service;

import java.util.List;

/* AI 답변 저장 공통 경로 (일반 채팅·학술 검색이 같이 씀)
   대화 기억에는 질문=User, 답=Assistant 순서로 넣고, 답은 GptChat(DB)에 저장한다. */
@Slf4j
@Service
public class ChatResultService {

    // 지도 표시용 마커는 화면용이라 대화 기억(다음 프롬프트)에는 넣지 않는다
    public static final String MAP_MARKER_REGEX = "\\[\\[MAP_START:.*?:MAP_END\\]\\]";

    private final ChatMemory chatMemory;
    private final ShowChatRepository showChatRepository;
    private final GptChatRepository gptChatRepository;

    public ChatResultService(ChatMemory chatMemory, ShowChatRepository showChatRepository, GptChatRepository gptChatRepository) {
        this.chatMemory = chatMemory;
        this.showChatRepository = showChatRepository;
        this.gptChatRepository = gptChatRepository;
    }

    public SaveResultResponse save(Long showChatKey, UserMessage question, String response) {
        if (response == null || showChatKey == null) {
            log.warn("[saveResult] 응답이 null이거나 showChatKey가 없어 저장 생략");
            return new SaveResultResponse(response, null);
        }
        String conversationId = showChatKey.toString();
        String cleanResponse = response.replaceAll(MAP_MARKER_REGEX, "").trim();
        // 질문·답을 한 번에 넣어 Redis 저장도 한 번만 일어나게 한다
        chatMemory.add(conversationId, List.of(question, new AssistantMessage(cleanResponse)));
        GptChat gptChat = GptChat.builder()
                .gptChatContents(response)
                .showChat(showChatRepository.findById(showChatKey).orElse(null))
                .build();
        GptChat saved = gptChatRepository.save(gptChat);
        log.info("[saveResult] showChatKey={}, gptChatKey={}, 응답 길이={}", showChatKey, saved.getGptChatKey(), response.length());
        return new SaveResultResponse(response, saved.getGptChatKey());
    }

    // 답(GptChat)이 아직 DB에 있는지 — 채팅방이 지워졌으면 false
    public boolean isSaved(Long gptChatKey) {
        return gptChatRepository.existsById(gptChatKey);
    }
}
