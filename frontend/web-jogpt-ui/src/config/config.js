// Docker 이미지는 빌드 때 VITE_API_ORIGIN=""(빈 값)을 넣어 화면과 같은 주소로 API를 부른다(상대 경로).
// 그래서 jogpt.agentcloudllm.me처럼 어느 도메인에 올려도 다시 빌드할 필요가 없다. 값이 없으면(npm run dev 등) 아래 기본 주소
const API_ORIGIN = import.meta.env.VITE_API_ORIGIN ?? /*'http://localhost:8082'*/ 'https://agentcloudllm.me';

const CONFIG = {
    // localhost 사용 <-> 실제 서버 사용 사이를 토글하려면 위 API_ORIGIN 기본값을 바꾼다
    API_CONTENTS_URL: API_ORIGIN, // GPT 서버(8082)
    API_BASE_URL: API_ORIGIN,     // 인증 서버(8086)
    AI_JO_GTP: API_ORIGIN,
    AI_MEMBERSECURITY: API_ORIGIN
};

export default CONFIG;
