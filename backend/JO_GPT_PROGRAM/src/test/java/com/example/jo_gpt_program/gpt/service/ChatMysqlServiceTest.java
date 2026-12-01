package com.example.jo_gpt_program.gpt.service;

import com.example.entitycom.entity.chat.ShowChat;
import com.example.entitycom.entity.log.CreateTimeLogs;
import com.example.entitycom.entity.member.Members;
import com.example.entitycom.entity.member.MyChat;
import com.example.jo_gpt_program.gpt.dto.MyChatDTO;
import com.example.jo_gpt_program.gpt.repository.jpa.CreateTimeRepository;
import com.example.jo_gpt_program.gpt.repository.jpa.MemberRepository;
import com.example.jo_gpt_program.gpt.repository.jpa.MyChatRepository;
import jakarta.transaction.Transactional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.lang.reflect.Modifier;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ChatMysqlServiceTest {

    private final MyChatRepository myChatRepository = mock(MyChatRepository.class);
    private final MemberRepository memberRepository = mock(MemberRepository.class);
    private final ShowChatService showChatService = mock(ShowChatService.class);
    private final CreateTimeRepository createTimeRepository = mock(CreateTimeRepository.class);
    private final ChatMysqlService service =
            new ChatMysqlService(myChatRepository, memberRepository, showChatService, createTimeRepository);

    @Test
    void 메시지_저장시_생성시각_로그가_저장된_MyChat을_FK로_가리킨다() {
        Members member = Members.builder().memberKey(1L).build();
        ShowChat room = ShowChat.builder().showChatKey(10L).members(member).build();
        when(memberRepository.findByMemberKey(1L)).thenReturn(Optional.of(member));
        when(showChatService.findShowNumber(10L)).thenReturn(room);
        when(myChatRepository.save(any(MyChat.class))).thenAnswer(inv -> {
            MyChat c = inv.getArgument(0);
            c.setId(100L);
            return c;
        });

        String saved = service.userInfo(1L, MyChatDTO.builder().showChatKey(10L).myChatContents("안녕").build());

        assertThat(saved).isEqualTo("안녕");
        ArgumentCaptor<MyChat> chat = ArgumentCaptor.forClass(MyChat.class);
        verify(myChatRepository).save(chat.capture());
        assertThat(chat.getValue().getCreateTimeLogs()).isNull(); // cascade로 FK 없는 고아 로그를 만들지 않음
        ArgumentCaptor<CreateTimeLogs> log = ArgumentCaptor.forClass(CreateTimeLogs.class);
        verify(createTimeRepository).save(log.capture());
        assertThat(log.getValue().getMyChatKey().getMyChatKey()).isEqualTo(100L);
    }

    @Test
    void 트랜잭션은_컨트롤러가_부르는_userInfo에_걸려있다() throws Exception {
        // 같은 클래스 안 호출(self-invocation)로 @Transactional이 무시되던 구조 회귀 방지
        assertThat(ChatMysqlService.class.getMethod("userInfo", Long.class, MyChatDTO.class)
                .isAnnotationPresent(Transactional.class)).isTrue();
        assertThat(Modifier.isPrivate(ChatMysqlService.class
                .getDeclaredMethod("myChat", MyChatDTO.class, Members.class).getModifiers())).isTrue();
    }
}
