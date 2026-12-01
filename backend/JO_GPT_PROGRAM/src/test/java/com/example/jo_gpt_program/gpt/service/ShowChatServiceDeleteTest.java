package com.example.jo_gpt_program.gpt.service;

import com.example.entitycom.entity.chat.ShowChat;
import com.example.entitycom.entity.gpt.GptChat;
import com.example.entitycom.entity.member.Members;
import com.example.jo_gpt_program.gpt.config.filter.UserInfoDto;
import com.example.jo_gpt_program.gpt.repository.jpa.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.mockito.Mockito.*;

/* 채팅방 삭제: Chroma·Redis 정리는 DB 커밋 뒤에만 (롤백되면 외부 데이터는 남아 있어야 함) */
class ShowChatServiceDeleteTest {

    private final ShowChatRepository showChatRepository = mock(ShowChatRepository.class);
    private final RagService ragService = mock(RagService.class);
    private final ChatMemory chatMemory = mock(ChatMemory.class);
    private final ShowChatService service = new ShowChatService(showChatRepository, mock(MemberRepository.class),
            mock(MyChatRepository.class), mock(CreateTimeRepository.class), mock(GptChatRepository.class), ragService, chatMemory);
    private ShowChat room;

    @BeforeEach
    void setUp() {
        UserInfoDto user = UserInfoDto.builder().memberId("1").build();
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(user, null, List.of()));
        GptChat answer = GptChat.builder().GptChatKey(55L).gptChatContents("a").build();
        room = ShowChat.builder().showChatKey(9L).members(Members.builder().memberKey(1L).build())
                .gptChat(Set.of(answer)).build();
        when(showChatRepository.findShowChatByShowChatKey(9L)).thenReturn(Optional.of(room));
        TransactionSynchronizationManager.initSynchronization();
    }

    @AfterEach
    void tearDown() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
        SecurityContextHolder.clearContext();
    }

    @Test
    void 커밋_전에는_외부_정리를_하지_않고_커밋_후에_한다() {
        service.deleteChat(9L);

        verify(showChatRepository).delete(room);
        verifyNoInteractions(ragService, chatMemory);

        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);

        verify(ragService).deleteByEntityIds(List.of(55L));
        verify(chatMemory).clear("9");
    }

    @Test
    void 롤백되면_외부_데이터를_지우지_않는다() {
        service.deleteChat(9L);

        TransactionSynchronizationManager.getSynchronizations()
                .forEach(s -> s.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));

        verifyNoInteractions(ragService, chatMemory);
    }

    @Test
    void 커밋_후_Redis_정리가_실패해도_예외를_던지지_않는다() {
        doThrow(new RuntimeException("redis down")).when(chatMemory).clear("9");
        service.deleteChat(9L);

        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);

        verify(ragService).deleteByEntityIds(List.of(55L));
    }
}
