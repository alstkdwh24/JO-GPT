package com.example.jo_gpt_program.gpt.config.redis;

import com.example.jo_gpt_program.gpt.dto.ChatLine;
import com.example.jo_gpt_program.gpt.repository.jpa.GptChatRepository;
import com.example.jo_gpt_program.gpt.repository.jpa.MyChatRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.domain.Pageable;
import org.springframework.data.redis.core.ListOperations;
import org.springframework.data.redis.core.RedisOperations;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.SessionCallback;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class RedisChatMemoryRepositoryTest {

    @SuppressWarnings("unchecked")
    private final RedisTemplate<String, String> redisTemplate = mock(RedisTemplate.class);
    @SuppressWarnings("unchecked")
    private final ListOperations<String, String> listOps = mock(ListOperations.class);
    private final MyChatRepository myChatRepository = mock(MyChatRepository.class);
    private final GptChatRepository gptChatRepository = mock(GptChatRepository.class);
    private final RedisChatMemoryRepository repository =
            new RedisChatMemoryRepository(redisTemplate, myChatRepository, gptChatRepository);

    @SuppressWarnings({"unchecked", "rawtypes"})
    private RedisOperations<String, String> runCapturedCallback(ListOperations<String, String> txListOps) {
        ArgumentCaptor<SessionCallback> callback = ArgumentCaptor.forClass(SessionCallback.class);
        verify(redisTemplate).execute(callback.capture());
        RedisOperations<String, String> ops = mock(RedisOperations.class);
        when(ops.opsForList()).thenReturn(txListOps);
        callback.getValue().execute(ops);
        return ops;
    }

    @Test
    @SuppressWarnings("unchecked")
    void saveAll은_지우기_넣기_만료를_MULTI_EXEC_하나로_묶는다() {
        repository.saveAll("7", List.of(new UserMessage("질문"), new AssistantMessage("답")));

        // 템플릿에서 바로 지우거나 넣지 않고 트랜잭션 콜백 안에서만 실행
        verify(redisTemplate, never()).delete(anyString());
        verify(redisTemplate, never()).opsForList();

        ListOperations<String, String> txListOps = mock(ListOperations.class);
        RedisOperations<String, String> ops = runCapturedCallback(txListOps);

        InOrder order = inOrder(ops, txListOps);
        order.verify(ops).multi();
        order.verify(ops).delete("chat:memory:7");
        order.verify(txListOps).rightPushAll("chat:memory:7", List.of("USER:질문", "ASSISTANT:답"));
        order.verify(ops).expire("chat:memory:7", Duration.ofHours(1));
        order.verify(ops).exec();
    }

    @Test
    @SuppressWarnings("unchecked")
    void 빈_목록_저장은_지우기만_한다() {
        repository.saveAll("7", List.of());

        ListOperations<String, String> txListOps = mock(ListOperations.class);
        RedisOperations<String, String> ops = runCapturedCallback(txListOps);

        verify(ops).delete("chat:memory:7");
        verify(ops).exec();
        verifyNoInteractions(txListOps);
    }

    @Test
    void Redis에_기억이_있으면_DB를_보지_않는다() {
        when(redisTemplate.opsForList()).thenReturn(listOps);
        when(listOps.range("chat:memory:7", 0, -1)).thenReturn(List.of("USER:안녕:하세요", "ASSISTANT:네"));

        List<Message> messages = repository.findByConversationId("7");

        assertThat(messages).extracting(Message::getText).containsExactly("안녕:하세요", "네");
        assertThat(messages.get(0)).isInstanceOf(UserMessage.class);
        verifyNoInteractions(myChatRepository, gptChatRepository);
    }

    @Test
    void 기억이_만료되면_DB_최근_대화를_시간순으로_복원한다() {
        when(redisTemplate.opsForList()).thenReturn(listOps);
        when(listOps.range("chat:memory:7", 0, -1)).thenReturn(List.of());
        // 리포지토리는 최신순(키 내림차순)으로 준다
        when(myChatRepository.findRecentLines(eq(7L), any(Pageable.class)))
                .thenReturn(List.of(new ChatLine(50L, "지금 질문"), new ChatLine(30L, "두번째 질문"), new ChatLine(10L, "첫 질문")));
        when(gptChatRepository.findRecentLines(eq(7L), any(Pageable.class)))
                .thenReturn(List.of(new ChatLine(40L, "두번째 답\n[[MAP_START:1,2:MAP_END]]"), new ChatLine(20L, "첫 답")));

        List<Message> messages = repository.findByConversationId("7");

        // 답이 아직 없는 마지막 질문(50)은 빼고, 지도 마커는 지운다
        assertThat(messages).extracting(Message::getText).containsExactly("첫 질문", "첫 답", "두번째 질문", "두번째 답");
        assertThat(messages).extracting(m -> m.getClass().getSimpleName())
                .containsExactly("UserMessage", "AssistantMessage", "UserMessage", "AssistantMessage");
        // 복원 결과를 Redis에 다시 써서 같은 요청의 저장 경로가 DB를 또 읽지 않게 한다
        verify(redisTemplate, times(1)).execute(any(SessionCallback.class));
    }

    @Test
    void 복원은_최근_10개까지만() {
        when(redisTemplate.opsForList()).thenReturn(listOps);
        when(listOps.range(anyString(), anyLong(), anyLong())).thenReturn(null);
        List<ChatLine> questions = new ArrayList<>();
        List<ChatLine> answers = new ArrayList<>();
        LongStream.rangeClosed(1, 10).map(i -> 21 - i).forEach(i -> { // 최신순 20..11
            if (i % 2 == 1) questions.add(new ChatLine(i, "q" + i)); else answers.add(new ChatLine(i, "a" + i));
        });
        questions.add(new ChatLine(1L, "q1"));
        answers.add(new ChatLine(2L, "a2"));
        when(myChatRepository.findRecentLines(eq(7L), any(Pageable.class))).thenReturn(questions);
        when(gptChatRepository.findRecentLines(eq(7L), any(Pageable.class))).thenReturn(answers);

        List<Message> messages = repository.findByConversationId("7");

        assertThat(messages).hasSize(10);
        assertThat(messages.get(0).getText()).isEqualTo("q11");
        assertThat(messages.get(9).getText()).isEqualTo("a20");
    }

    @Test
    void 숫자가_아닌_대화ID나_DB_오류면_빈_기억으로_진행한다() {
        when(redisTemplate.opsForList()).thenReturn(listOps);
        when(listOps.range(anyString(), anyLong(), anyLong())).thenReturn(List.of());

        assertThat(repository.findByConversationId("abc")).isEmpty();
        verifyNoInteractions(myChatRepository);
        verify(redisTemplate, never()).execute(any(SessionCallback.class)); // 복원할 게 없으면 쓰지 않음

        when(myChatRepository.findRecentLines(eq(7L), any(Pageable.class)))
                .thenThrow(new DataAccessResourceFailureException("db down"));
        assertThat(repository.findByConversationId("7")).isEmpty();
    }
}
