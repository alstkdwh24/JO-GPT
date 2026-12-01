package com.example.jo_gpt_program.gpt.repository.jpa;

import com.example.entitycom.entity.member.MyChat;
import com.example.jo_gpt_program.gpt.dto.ChatLine;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository("myChatRepository")
public interface MyChatRepository extends JpaRepository <MyChat, Long>{

    // Redis 대화 기억이 만료됐을 때 복원용: 키·내용 컬럼만 최신순으로 (엔티티를 통째로 읽으면 생성시각 1:1 조회가 행마다 추가로 나감)
    @Query("select new com.example.jo_gpt_program.gpt.dto.ChatLine(m.myChatKey, m.myChatContents) "
            + "from MyChat m where m.showChat.showChatKey = :showChatKey order by m.myChatKey desc")
    List<ChatLine> findRecentLines(@Param("showChatKey") Long showChatKey, Pageable pageable);
}
