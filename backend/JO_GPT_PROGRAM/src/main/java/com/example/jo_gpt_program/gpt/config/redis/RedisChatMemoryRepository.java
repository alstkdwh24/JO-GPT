package com.example.jo_gpt_program.gpt.config.redis;

import com.example.jo_gpt_program.gpt.dto.ChatLine;
import com.example.jo_gpt_program.gpt.repository.jpa.GptChatRepository;
import com.example.jo_gpt_program.gpt.repository.jpa.MyChatRepository;
import com.example.jo_gpt_program.gpt.service.ChatResultService;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.NonNull;
import org.springframework.ai.chat.memory.ChatMemoryRepository;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.dao.DataAccessException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.redis.core.RedisOperations;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.SessionCallback;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

@Slf4j
@Component
public class RedisChatMemoryRepository implements ChatMemoryRepository {
    private static final Duration TTL = Duration.ofHours(1);
    // AiConfig의 MessageWindowChatMemory.maxMessages(10)와 맞춘다 (복원한 기억이 평소 기억보다 길지 않게)
    static final int REFILL_SIZE = 10;

    // 데이터가 깨지거나 하기 때문에 직렬화 방식은 통일해야 한다.
    private final RedisTemplate<String, String> redisTemplate;
    private final MyChatRepository myChatRepository;
    private final GptChatRepository gptChatRepository;


    public RedisChatMemoryRepository(RedisTemplate<String, String> redisTemplate, MyChatRepository myChatRepository, GptChatRepository gptChatRepository) {
        this.redisTemplate = redisTemplate;
        this.myChatRepository = myChatRepository;
        this.gptChatRepository = gptChatRepository;
    }

    private String getKey(String conversationId) {
        return "chat:memory:" + conversationId;
    }
    // 모든 채팅방 ID 목록 반환
    @Override
    public @NonNull List<String> findConversationIds() {
        // 저장된 모든 Key 조회 (선택사항)
        return List.of();
    }


    // 대화 조회 — Redis 기억이 TTL(1시간)로 사라졌으면 DB의 최근 대화로 다시 채운다
    @Override
    public @NonNull List<Message> findByConversationId(String conversationId) {
        List<String> messages = redisTemplate.opsForList().range(getKey(conversationId), 0, -1);
        if (messages == null || messages.isEmpty()) {
            List<Message> restored = loadRecentFromDb(conversationId);
            // 복원한 기억을 Redis에 다시 써 둔다 — 같은 요청의 저장 경로(ChatMemory.add)가 다시 조회할 때 DB를 또 읽지 않게
            if (!restored.isEmpty()) {
                saveAll(conversationId, restored);
            }
            return restored;
        }
        log.debug("메모리 메시지 conversationId={}, 개수={}", conversationId, messages.size()); // 내용은 개인정보라 남기지 않음
        return messages.stream().map(RedisChatMemoryRepository::toMessage).toList();
    }

    private static Message toMessage(String stored) {
        String[] parts = stored.split(":", 2);
        String text = parts.length > 1 ? parts[1] : "";
        return parts[0].equals("USER") ? new UserMessage(text) : new AssistantMessage(text);
    }

    // conversationId = 채팅방 키(showChatKey). 질문(MyChat)·답(GptChat)을 키(TSID) 순으로 합쳐 최근 REFILL_SIZE개만 쓴다
    List<Message> loadRecentFromDb(String conversationId) {
        Long showChatKey;
        try {
            showChatKey = Long.valueOf(conversationId);
        } catch (NumberFormatException e) {
            return List.of();
        }
        try {
            PageRequest recent = PageRequest.of(0, REFILL_SIZE);
            record Entry(Long key, Message message) {}
            List<Entry> entries = new ArrayList<>();
            for (ChatLine line : myChatRepository.findRecentLines(showChatKey, recent)) {
                if (line.contents() != null && !line.contents().isBlank()) {
                    entries.add(new Entry(line.key(), new UserMessage(line.contents())));
                }
            }
            for (ChatLine line : gptChatRepository.findRecentLines(showChatKey, recent)) {
                if (line.contents() != null && !line.contents().isBlank()) {
                    String clean = line.contents().replaceAll(ChatResultService.MAP_MARKER_REGEX, "").trim();
                    entries.add(new Entry(line.key(), new AssistantMessage(clean)));
                }
            }
            entries.sort(Comparator.comparing(Entry::key));
            // 답이 아직 없는 마지막 질문(지금 처리 중인 질문은 /myContents가 먼저 DB에 넣는다)은 빼서 프롬프트에 두 번 들어가지 않게 한다
            while (!entries.isEmpty() && entries.get(entries.size() - 1).message() instanceof UserMessage) {
                entries.remove(entries.size() - 1);
            }
            List<Message> restored = entries.subList(Math.max(0, entries.size() - REFILL_SIZE), entries.size())
                    .stream().map(Entry::message).toList();
            log.debug("[chatMemory] DB에서 대화 복원 conversationId={}, 개수={}", conversationId, restored.size());
            return restored;
        } catch (DataAccessException e) {
            // 복원 실패는 기억 없이 답하는 것으로 대신한다 (채팅 자체를 실패시키지 않음)
            log.warn("[chatMemory] DB에서 대화 복원 실패 conversationId={}", conversationId, e);
            return List.of();
        }
    }

    // 대화 저장 — 지우기·넣기·만료 설정을 MULTI/EXEC로 묶어, 중간에 실패하거나 다른 요청이 끼어도 기억이 비거나 TTL 없이 남지 않게 한다
    @Override
    public void saveAll(String conversationId, List<Message> messages) {
        String key = getKey(conversationId);
        // Message 객체 대신 텍스트만 저장
        List<String> texts = messages.stream()
                .map(m -> m.getMessageType().name() + ":" + m.getText())
                .toList();
        log.debug("saveAll 호출됨 key={}, 개수={}", key, texts.size());

        redisTemplate.execute(new SessionCallback<List<Object>>() {
            @Override
            @SuppressWarnings("unchecked")
            public <K, V> List<Object> execute(@NonNull RedisOperations<K, V> operations) throws DataAccessException {
                RedisOperations<String, String> ops = (RedisOperations<String, String>) operations;
                ops.multi();
                ops.delete(key);
                if (!texts.isEmpty()) {
                    ops.opsForList().rightPushAll(key, texts);
                    ops.expire(key, TTL);
                }
                return ops.exec();
            }
        });
    }
    // 대화 삭제

    @Override
    public void deleteByConversationId(String conversationId) {
        redisTemplate.delete(getKey(conversationId));  // ← 통일!
    }
}
