package com.example.jo_gpt_program.gpt.service;

import com.example.entitycom.entity.chat.ShowChat;
import com.example.entitycom.entity.gpt.GptChat;
import com.example.jo_gpt_program.gpt.dto.SaveResultResponse;
import com.example.jo_gpt_program.gpt.repository.jpa.GptChatRepository;
import com.example.jo_gpt_program.gpt.repository.jpa.ShowChatRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ChatResultServiceTest {

    private final ChatMemory chatMemory = mock(ChatMemory.class);
    private final ShowChatRepository showChatRepository = mock(ShowChatRepository.class);
    private final GptChatRepository gptChatRepository = mock(GptChatRepository.class);
    private final ChatResultService service = new ChatResultService(chatMemory, showChatRepository, gptChatRepository);

    @Test
    @SuppressWarnings("unchecked")
    void 질문은_User_답은_Assistant로_기억하고_답은_DB에_저장한다() {
        ShowChat room = ShowChat.builder().showChatKey(7L).build();
        when(showChatRepository.findById(7L)).thenReturn(Optional.of(room));
        when(gptChatRepository.save(any(GptChat.class))).thenAnswer(inv -> {
            GptChat g = inv.getArgument(0);
            g.setId(99L);
            return g;
        });

        SaveResultResponse result = service.save(7L, new UserMessage("질문"), "답변\n[[MAP_START:CURRENT:카페:MAP_END]]");

        ArgumentCaptor<List<Message>> captor = ArgumentCaptor.forClass(List.class);
        verify(chatMemory).add(eq("7"), captor.capture());
        List<Message> saved = captor.getValue();
        assertThat(saved).hasSize(2);
        assertThat(saved.get(0)).isInstanceOf(UserMessage.class);
        assertThat(saved.get(0).getText()).isEqualTo("질문");
        assertThat(saved.get(1)).isInstanceOf(AssistantMessage.class);
        assertThat(saved.get(1).getText()).isEqualTo("답변"); // 지도 마커는 기억에서 제외

        ArgumentCaptor<GptChat> gptCaptor = ArgumentCaptor.forClass(GptChat.class);
        verify(gptChatRepository).save(gptCaptor.capture());
        assertThat(gptCaptor.getValue().getShowChat()).isSameAs(room);
        assertThat(gptCaptor.getValue().getGptChatContents()).contains("MAP_START"); // 화면용 원문은 DB에 그대로
        assertThat(result.id()).isEqualTo(99L);
    }

    @Test
    void 채팅방_키나_응답이_없으면_저장하지_않는다() {
        assertThat(service.save(null, new UserMessage("q"), "a").id()).isNull();
        assertThat(service.save(1L, new UserMessage("q"), null).id()).isNull();
        verifyNoInteractions(chatMemory, gptChatRepository);
    }
}
