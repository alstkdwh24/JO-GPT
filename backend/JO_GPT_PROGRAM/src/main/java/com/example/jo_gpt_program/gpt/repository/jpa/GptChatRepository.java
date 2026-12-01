package com.example.jo_gpt_program.gpt.repository.jpa;

import com.example.entitycom.entity.gpt.GptChat;
import com.example.jo_gpt_program.gpt.dto.ChatLine;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface GptChatRepository extends JpaRepository<GptChat, Long> {

    // Redis 대화 기억 복원용 (GptChat의 키 필드 이름이 대문자로 시작하는 GptChatKey라 JPQL도 그 이름을 쓴다)
    @Query("select new com.example.jo_gpt_program.gpt.dto.ChatLine(g.GptChatKey, g.gptChatContents) "
            + "from GptChat g where g.showChat.showChatKey = :showChatKey order by g.GptChatKey desc")
    List<ChatLine> findRecentLines(@Param("showChatKey") Long showChatKey, Pageable pageable);
}
