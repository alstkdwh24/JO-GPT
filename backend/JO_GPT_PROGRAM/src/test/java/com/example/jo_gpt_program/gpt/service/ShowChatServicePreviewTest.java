package com.example.jo_gpt_program.gpt.service;

import com.example.entitycom.entity.chat.ShowChat;
import com.example.entitycom.entity.member.Members;
import com.example.entitycom.entity.member.MyChat;
import com.example.jo_gpt_program.gpt.dto.ShowChatDTO;
import com.example.jo_gpt_program.gpt.repository.jpa.*;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.memory.ChatMemory;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/* 채팅 목록 미리보기: 공백이 많은 긴 메시지에서 500(StringIndexOutOfBounds)이 나던 회귀 방지 */
class ShowChatServicePreviewTest {

    private static MyChat chat(long key, String contents) {
        return MyChat.builder().myChatKey(key).myChatContents(contents).build();
    }

    @Test
    void 공백이_많은_50자_이상_메시지도_예외없이_50자로_자른다() {
        // 공백 치환 전 길이 기준으로 자르면 터지던 입력: 치환 후 길이가 50보다 짧아진다
        String text = "가    ".repeat(30); // 150자 → 치환 후 "가 가 ... 가" 59자(trim 후)
        String preview = ShowChatService.previewOf(Set.of(chat(1L, text)));
        assertThat(preview).hasSize(50).doesNotContain("  ");

        String shortAfterReplace = "가" + " ".repeat(100) + "나"; // 102자 → 치환 후 3자
        assertThat(ShowChatService.previewOf(Set.of(chat(1L, shortAfterReplace)))).isEqualTo("가 나");
    }

    @Test
    void null_빈_내용과_빈_목록은_예외없이_처리한다() {
        assertThat(ShowChatService.previewOf(null)).isNull();
        assertThat(ShowChatService.previewOf(Set.of())).isNull();
        assertThat(ShowChatService.previewOf(Set.of(chat(1L, null)))).isNull();
        assertThat(ShowChatService.previewOf(Set.of(chat(1L, "")))).isEmpty();
        assertThat(ShowChatService.previewOf(Set.of(chat(1L, "   \n\t ")))).isEmpty();
    }

    @Test
    void 미리보기는_키가_가장_작은_첫_메시지로_고정된다() {
        Set<MyChat> chats = new LinkedHashSet<>(List.of(chat(30L, "셋째"), chat(10L, "첫째"), chat(20L, "둘째")));
        assertThat(ShowChatService.previewOf(chats)).isEqualTo("첫째");
    }

    @Test
    void 이모지가_경계에_걸려도_반쪽_문자를_만들지_않는다() {
        String text = "😀".repeat(60);
        String preview = ShowChatService.previewOf(Set.of(chat(1L, text)));
        assertThat(preview.codePointCount(0, preview.length())).isEqualTo(50);
        assertThat(Character.isHighSurrogate(preview.charAt(preview.length() - 1))).isFalse();
    }

    @Test
    void 채팅_목록_조회가_긴_공백_메시지에서도_200_응답용_DTO를_만든다() {
        ShowChatRepository showChatRepository = mock(ShowChatRepository.class);
        ShowChatService service = new ShowChatService(showChatRepository, mock(MemberRepository.class),
                mock(MyChatRepository.class), mock(CreateTimeRepository.class), mock(GptChatRepository.class),
                mock(RagService.class), mock(ChatMemory.class));
        Members member = mock(Members.class);
        ShowChat room = ShowChat.builder().showChatKey(1L)
                .myChat(Set.of(chat(5L, "질문" + " ".repeat(80) + "끝"))).build();
        when(showChatRepository.findByMembers(member)).thenReturn(Set.of(room));

        Set<ShowChatDTO> result = service.findShowChatNumber(member);

        assertThat(result).singleElement()
                .extracting(ShowChatDTO::getShowMyChatContents).isEqualTo("질문 끝");
    }
}
