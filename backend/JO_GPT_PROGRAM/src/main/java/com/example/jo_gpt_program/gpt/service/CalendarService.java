package com.example.jo_gpt_program.gpt.service;

import com.google.api.client.googleapis.javanet.GoogleNetHttpTransport;
import com.google.api.client.json.gson.GsonFactory;
import com.google.api.client.util.DateTime;
import com.google.api.services.calendar.Calendar;
import com.google.api.services.calendar.model.Event;
import com.google.api.services.calendar.model.EventDateTime;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.List;


@Service
@RequiredArgsConstructor
public class CalendarService {

    private final GoogleApiService googleApiService;

    // 두 메서드가 같은 방식으로 캘린더 객체를 만들므로 한 곳에 둔다
    private Calendar buildCalendar(Long memberKey) throws GeneralSecurityException, IOException {
        return new Calendar.Builder(
                GoogleNetHttpTransport.newTrustedTransport(), // Google 서버와 안전하게 통신할 HTTP 전송 객체
                GsonFactory.getDefaultInstance(), // JSON <-> Java 객체 변환기
                googleApiService.getCredentials(memberKey) // memberKey로 DB의 accessToken을 꺼내 만든 Google API 인증 객체
        ).setApplicationName("jo-gpt").build(); // Google 서버에 "jo-gpt 앱"이라는 이름표를 달고 캘린더 객체 생성
    }

    // 일정 목록 조회
    public List<String> getEvents(Long memberKey) throws Exception {
        // 캘린더 객체
        Calendar calendar = buildCalendar(memberKey);

        return calendar.events().list("primary")
                .setMaxResults(10) // 최대 10개의 일정
                .setOrderBy("startTime") // 시작한 순서대로
                .setSingleEvents(true)  // 반복이벤트를 개별 이벤트로 풀어서 가져옴
                .execute() // api 요청을 실제로 서버에 보내고 결과를 받아오는 메서드
                .getItems().stream() // execute 로 요청을 보냄 그러면 Event 객체 반환 List<Event> 반환
                .map(e -> e.getSummary() + " | " + e.getStart().getDateTime())
                .toList();
    }

    // 일정 생성
    public void createEvent(Long memberKey, String title, String startDateTime, String endDateTime) throws Exception {
        Calendar calendar = buildCalendar(memberKey);
        Event event = new Event()  // 빈 일정 객체 하나 만들어줘
                .setSummary(title) // 일정 제목 설정
                .setStart(new EventDateTime().setDateTime(new DateTime(startDateTime))) // 일정 시작 시간 마감 시간 설정
                .setEnd(new EventDateTime().setDateTime(new DateTime(endDateTime)));
        calendar.events().insert("primary", event) // 캘린더의 이벤트 기능을 사용하면서 위에서 만든 일정 객체 삽입
                .execute(); // 실제로 Google 서버에 전송
    }
}
