package com.example.jo_gpt_program.gpt.service;

import com.example.jo_gpt_program.gpt.dto.MyChatDTO;
import com.example.jo_gpt_program.gpt.dto.SaveResultResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.genai.Client;
import com.google.genai.types.Content;
import com.google.genai.types.GenerateContentConfig;
import com.google.genai.types.GenerateContentResponse;
import com.google.genai.types.HttpOptions;
import jakarta.annotation.PreDestroy;
import com.google.genai.types.Part;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.NonNull;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.content.Media;
import org.springframework.ai.google.genai.GoogleGenAiChatOptions;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.scheduling.concurrent.CustomizableThreadFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.MimeTypeUtils;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

@Slf4j
@Service("geminiService")
public class GeminiService {
    @Value("${spring.llm.key}")
    private String geminiApiKey;
    private final ChatClient chatClient;
    private final ChatModel chatModel;
    private final ChatMemory chatMemory;
    private final RagService ragService;

    private final ChatResultService chatResultService;
    private final ScholarSearchService scholarSearchService;


    private final VectorStore vectorStore;

    private final KakaoMapService kakaoMapService;
    private final GoogleService googleService;

    private final AlertService alertService;


    private static final List<String> MAP_KEYWORDS = List.of("카페", "커피숍", "커피전문점", "맛집", "식당", "음식점", "레스토랑", "한식당", "고깃집", "분식", "분식집", "술집", "이자카야", "바", "펍", "포차", "빵집", "베이커리", "디저트", "아이스크림", "공원", "해변", "해수욕장", "계곡", "산", "호수", "폭포", "섬", "쇼핑몰", "백화점", "마트", "시장", "아울렛", "박물관", "미술관", "갤러리", "전시관", "전시회", "도서관", "스터디카페", "독서실", "헬스장", "피트니스", "수영장", "볼링장", "당구장", "호텔", "모텔", "펜션", "게스트하우스", "리조트", "놀이공원", "워터파크", "동물원", "식물원", "병원", "약국", "은행", "편의점", "영화관", "공연장", "극장", "어디", "위치", "장소", "지도", "근처", "주변");
    // "알려줘"·"찾아줘"는 장소와 무관한 질문에도 거의 다 들어가 장소 추출 LLM 호출을 매번 부르던 키워드라 뺐다 (장소 유형·위치 단어로 판단)

    private static final int GENAI_TIMEOUT_MS = 120_000; // 이미지 생성은 오래 걸릴 수 있어 30초보다 길게

    // 알림·벡터 저장 전용 풀: 스레드 2~4개, 대기 100건까지. 넘치면 버리고 로그
    private final ThreadPoolExecutor afterResponseExecutor = new ThreadPoolExecutor(
            2, 4, 60, TimeUnit.SECONDS, new ArrayBlockingQueue<>(100),
            new CustomizableThreadFactory("chat-after-"), new ThreadPoolExecutor.AbortPolicy());

    private volatile Client genAiClient;

    public GeminiService(ChatClient chatClient, ChatModel chatModel, ChatMemory chatMemory, RagService ragService, ChatResultService chatResultService, ScholarSearchService scholarSearchService, VectorStore vectorStore, KakaoMapService kakaoMapService, GoogleService googleService, AlertService alertService) {
        this.chatClient = chatClient;
        this.chatModel = chatModel;
        this.chatMemory = chatMemory;
        this.ragService = ragService;
        this.chatResultService = chatResultService;
        this.scholarSearchService = scholarSearchService;
        this.vectorStore = vectorStore;
        this.kakaoMapService = kakaoMapService;

        this.googleService = googleService;
        this.alertService = alertService;
    }

    // 장소 추출 규칙: 단독 추출(extractLocationWithAI)과 의도 분류에 붙여 한 번에 묻는 경우(GoogleService)가 같이 쓴다
    private static final String PLACE_RULES = """
            장소 유형 키워드: %s

            규칙:
            1. 지역명 + 장소유형 → 둘 다 반환  (예: 홍대 카페)
            2. 장소명만 있으면 → 그대로 반환  (예: 스타벅스)
            3. 장소유형만 있으면 → CURRENT_LOCATION:장소유형  (예: CURRENT_LOCATION:카페)
            4. 특정 불가 → NONE
            5. 특정 지역/역 언급 시 → 반드시 그 지역 장소만 반환
            6. 조사/어미(에서, 의, 으로, 쪽 등) 제거, 행정구역(시/구/동)은 유지
            """.formatted(String.join(", ", MAP_KEYWORDS));

    private String extractLocationWithAI(String userMessage) {
        String prompt = "다음 문장에서 지도 검색할 장소명을 추출하세요.\n" + PLACE_RULES
                + "\n결과만 반환, 설명 금지.\n문장: " + userMessage;

        try {
            return GoogleService.cleanPlace(this.modelCall(chatModel, prompt));
        } catch (Exception e) {
            log.warn("[extractLocationWithAI] AI 추출 실패 — 지도 없이 응답", e);
            return "NONE";
        }
    }

    // llm 모델과 설정 가져오기
    private String modelCall(ChatModel chatModel, String prompt) {
        ChatClient independentClient = ChatClient.builder(chatModel).build();
        return independentClient.prompt().options(GoogleGenAiChatOptions.builder().maxOutputTokens(200).build()).user(prompt).call().content();
    }

    // 키워드가 포함되면 작동
    private boolean isMapRequest(String message) {
        return message != null && MAP_KEYWORDS.stream().anyMatch(message::contains);
    }

    public String sendGeminiAI(MyChatDTO dto, String model, String customPrompt, Long memberKey) {
        // 지도 질문이면 의도 분류 호출에 장소 추출을 같이 붙여 LLM 호출 1번을 줄인다 (place가 null이면 mapLoad에서 따로 추출)
        String place = null;
        if (memberKey != null) {
            String placeRules = isMapRequest(dto.getMyChatContents()) ? PLACE_RULES : null;
            GoogleService.GoogleActionResult google = googleService.handleGoogleAction(dto.getMyChatContents(), memberKey, dto.getFiles(), dto.getFiles(), placeRules);
            if (google.reply() != null) return google.reply();
            place = google.place();
        }
        UserMessage message = this.userMessageGet(dto);
        String webResults = scholarSearchService.searchWithTavily(dto.getMyChatContents());
        String ragResult = (customPrompt != null && !customPrompt.isBlank()) ? "" : ragService.findDocument(dto.getMyChatContents(), memberKey);
        String systemPrompt = getString(customPrompt, webResults, ragResult);
        String conversationId = dto.getShowChatKey() != null ? dto.getShowChatKey().toString() : null;
        List<Message> history = conversationId != null ? chatMemory.get(conversationId) : List.of();

        // 대화 내용은 개인정보라 로그에 남기지 않는다 (ID·개수만)
        log.debug("[sendGeminiAI] conversationId={}, historySize={}", conversationId, history.size());

        if (model.contains("image")) {
            return sendGeminiImageDirect(dto.getMyChatContents(), dto.getFiles(), model, systemPrompt, dto.getShowChatKey(), conversationId, history, message, ragResult, memberKey, place);
        }
        String response = this.sendMessage(history, message, model, systemPrompt);
        log.info("[sendGeminiAI] conversationId={}, 응답 길이={}", conversationId, response == null ? 0 : response.length());
        response = this.mapLoad(dto.getMyChatContents(), response, place);
        SaveResultResponse saveResultResponse = this.saveResult(message, response, dto.getShowChatKey());
        runAfterResponse(memberKey, ragResult, response, saveResultResponse.id());
        return response;
    }

    /* 알림·벡터 저장은 응답에 필요 없으므로 기다리지 않는다. 전용 풀(크기 제한)에서 돌리고, 실패·풀 포화는 로그만 남겨 응답이 500이 되지 않게 한다 */
    private void runAfterResponse(Long memberKey, String ragResult, String response, Long gptChatKey) {
        submitAfterResponse("알림", () -> alertService.sendAlert(memberKey, response));
        submitAfterResponse("벡터 저장", () -> saveToVectorStore(ragResult, response, gptChatKey, memberKey));
    }

    private interface AfterTask {
        void run() throws Exception;
    }

    private void submitAfterResponse(String name, AfterTask task) {
        try {
            afterResponseExecutor.execute(() -> {
                try {
                    task.run();
                } catch (Exception e) {
                    log.error("[afterResponse] {} 실패", name, e);
                }
            });
        } catch (RejectedExecutionException e) {
            log.warn("[afterResponse] 작업 대기열이 가득 차 {} 생략", name);
        }
    }

    @PreDestroy
    void shutdown() {
        afterResponseExecutor.shutdown();
        Client client = genAiClient;
        if (client != null) client.close();
    }

    // 이미지 생성용 genai Client는 요청마다 만들지 않고 하나를 재사용한다 (키가 비어 있어도 서버 시작은 막지 않게 첫 사용 때 생성)
    private Client genAiClient() {
        Client client = genAiClient;
        if (client == null) {
            synchronized (this) {
                client = genAiClient;
                if (client == null) {
                    client = Client.builder()
                            .apiKey(geminiApiKey)
                            .httpOptions(HttpOptions.builder().timeout(GENAI_TIMEOUT_MS).build())
                            .build();
                    genAiClient = client;
                }
            }
        }
        return client;
    }

    private String sendGeminiImageDirect(String userMessage, List<MyChatDTO.FilePartDTO> files, String model, String systemText, Long showChatKey, String conversationId, List<Message> history, UserMessage message, String ragResult, Long memberKey, String place) {
        List<Part> parts = buildParts(userMessage, files);
        List<Content> contents = buildContents(history, parts);
        Content systemInstruction = systemInstruction(systemText);
        GenerateContentConfig config = generateContentConfigs(systemInstruction);
        GenerateContentResponse response = genAiClient().models.generateContent(model, contents, config);

        StringBuilder textBuilder = new StringBuilder();
        List<Map<String, String>> images = new ArrayList<>();
        showFile(textBuilder, images, response);

        String textContent = textBuilder.toString();
        log.info("[ImageGen] 결과 - text길이={}, 이미지수={}", textContent.length(), images.size());
        textContent = mapLoad(userMessage, textContent, place);
        UserMessage imageUserMessage = UserMessage.builder().text(userMessage).build();
        SaveResultResponse saveResultResponse =  saveResult(imageUserMessage, textContent, showChatKey);
        runAfterResponse(memberKey, ragResult, textContent, saveResultResponse.id());

        if (!images.isEmpty()) {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("text", textContent);
            result.put("images", images);
            try {
                return new ObjectMapper().writeValueAsString(result);
            } catch (Exception e) {
                log.error("이미지 응답 직렬화 실패", e);
            }
        }
        return textContent;
    }

    private SaveResultResponse saveResult(UserMessage message, String response, Long showChatKey) {
        return chatResultService.save(showChatKey, message, response);
    }

    // place: 의도 분류 때 같이 받은 장소 (null이면 여기서 따로 추출)
    private String mapLoad(String userMessage, String response, String place) {
        if (response != null && isMapRequest(userMessage)) {
            String location = place != null ? place : extractLocationWithAI(userMessage);
            log.debug("[search_map] 장소 추출 found={}", !"NONE".equals(location));
            if (location.equals("NONE") || location.isBlank()) {
                // 장소 특정 불가 → 지도 표시 안 함
            } else if (location.startsWith("CURRENT_LOCATION:")) {
                String placeType = location.split(":")[1];
                response = response + "\n[[MAP_START:CURRENT:" + placeType + ":MAP_END]]";
            } else {
                String coords = kakaoMapService.findMap(location);
                log.debug("[search_map] 좌표 found={}", coords != null);
                if (coords != null) {
                    response = response + "\n[[MAP_START:" + coords + ":MAP_END]]";
                }
            }
        }
        return response;
    }

    private String sendMessage(List<Message> history, UserMessage message, String model, String systemPrompt) {
        List<Message> allMessages = new ArrayList<>(history);
        allMessages.add(message);
        GoogleGenAiChatOptions options = GoogleGenAiChatOptions.builder().model(model).temperature(0.7).maxOutputTokens(6024).topP(0.9).topK(100).build();
        return chatClient.prompt().system(systemPrompt).messages(allMessages).options(options).call().content();
    }

    private UserMessage userMessageGet(MyChatDTO dto) {
        if (dto.getFiles() != null && !dto.getFiles().isEmpty()) {
            List<Media> mediaList = dto.getFiles().stream().filter(f -> f.getMimeType() != null).map(f -> new Media(MimeTypeUtils.parseMimeType(f.getMimeType()), new ByteArrayResource(Base64.getDecoder().decode(f.getData())))).toList();
            return UserMessage.builder().text(dto.getMyChatContents()).media(mediaList).build();
        } else {
            return UserMessage.builder().text(dto.getMyChatContents()).build();
        }
    }

    private static @NonNull String getString(String customPrompt, String webResults, String ragResult) {
        String today = LocalDate.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd"));
        String basePrompt = customPrompt != null && !customPrompt.isBlank() ? customPrompt : """
                당신은 JO-GPT 어시스턴트입니다.
                항상 한국어로 친절하게 답변하세요.
                이전 대화 내역을 기억하고 대화 맥락을 유지하며 답변하세요.
                """;
        String datePrompt = """
                # 시스템 지침: 현재 날짜 및 답변 출처 규칙
                
                ## 1. 현재 날짜 정보
                - 오늘은 **%s** 입니다.
                
                ## 2. 답변 생성 규칙 (필수 준수)
                1.  **최신 정보 우선:** 최신 정보가 필요한 질문은 반드시 **아래 웹 검색 결과**를 최우선으로 사용하여 답변하세요.
                2.  **검색 결과 부재 시:**
                    - 웹 검색 결과가 없거나 불충분한 경우에만 학습 데이터를 기반으로 답변하세요.
                    - 이 경우, 반드시 답변 끝에 **`"정확한 최신 정보는 직접 확인이 필요합니다."`**라는 문구를 토씨 하나 틀리지 말고 포함하세요.
                3.  **정보 정확성:** 답변을 작성하기 전에 제공하는 정보가 정확한지 다시 한번 스스로 검증하세요.
                """.formatted(today);
        return webResults.isBlank() ? ragResult.isBlank() ? basePrompt + datePrompt : ragResult + basePrompt + datePrompt : ragResult.isBlank() ? basePrompt + datePrompt + webResults : basePrompt + datePrompt + webResults + ragResult;
    }

    private void showFile(StringBuilder textBuilder, List<Map<String, String>> images, GenerateContentResponse response) {
        response.candidates().orElse(List.of()).forEach(candidate -> candidate.content().ifPresent(content -> content.parts().orElse(List.of()).forEach(part -> {
            log.info("[ImageGen] part - text={}, inlineData={}", part.text().isPresent(), part.inlineData().isPresent());
            part.text().ifPresent(textBuilder::append);
            part.inlineData().ifPresent(blob -> blob.data().ifPresent(data -> {
                log.info("[ImageGen] 이미지 추출 성공 mimeType={}, size={}bytes", blob.mimeType().orElse("unknown"), data.length);
                Map<String, String> img = new LinkedHashMap<>();
                img.put("mimeType", blob.mimeType().orElse("image/png"));
                img.put("data", Base64.getEncoder().encodeToString(data));
                images.add(img);
            }));
        })));
    }

    private GenerateContentConfig generateContentConfigs(Content systemInstruction) {
        return GenerateContentConfig.builder().systemInstruction(systemInstruction).responseModalities("TEXT", "IMAGE").maxOutputTokens(2048).build();
    }

    private Content systemInstruction(String systemText) {
        return Content.builder().role("system").parts(Part.fromText(systemText)).build();
    }

    private List<Content> buildContents(List<Message> history, List<Part> parts) {
        List<Content> contents = new ArrayList<>();
        for (Message msg : history) {
            String role = (msg instanceof AssistantMessage) ? "model" : "user";
            contents.add(Content.builder().role(role).parts(Part.fromText(msg.getText())).build());
        }
        contents.add(Content.builder().role("user").parts(parts).build());
        return contents;
    }

    private List<Part> buildParts(String userMessage, List<MyChatDTO.FilePartDTO> files) {
        List<Part> parts = new ArrayList<>();
        parts.add(Part.fromText(userMessage));
        if (files != null) {
            files.stream().filter(f -> f.getMimeType() != null && f.getData() != null).forEach(f -> parts.add(Part.fromBytes(Base64.getDecoder().decode(f.getData()), f.getMimeType())));
        }
        return parts;
    }

    // 벡터 db에 저장 로직
    private void saveToVectorStore(String ragResult, String llmAnswer, Long id, Long memberKey) {
        log.info("[saveToVectorStore 호출됨] ...");

        if (llmAnswer == null || llmAnswer.isBlank()) {
            log.warn("[saveToVectorStore] llmAnswer가 비어있어 저장 생략");
            return;
        }

        String context = ragResult == null || ragResult.isBlank() ? llmAnswer : "\n\n[RAG 검색 결과]\n" + ragResult + "\n\n[AI 답변]\n" + llmAnswer;
        ragService.saveDocument(context, "chat", "대화", id, memberKey, () -> id != null && chatResultService.isSaved(id));
    }


}