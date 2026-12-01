# members.member_id 유니크 제약 추가 (직접 실행용, 코드에서 자동 적용하지 않음)

## 왜 필요한가
- 가입 경로 두 곳이 "있는지 확인 → 없으면 저장" 순서라, 같은 아이디가 동시에 들어오면 둘 다 확인을 통과해 같은 `member_id`가 두 줄 생길 수 있다.
  - 일반 가입: `MemberService.signUp` (`existsByMemberId` → `save`)
  - 소셜 첫 로그인: `MemberService.upsertOAuthUser` (`existsByMemberId` → `save`)
- 두 줄이 생기면 이후 `findByMemberId`가 결과 2건으로 예외를 내서 그 회원은 로그인할 수 없다.
- 코드는 이미 유니크 위반(`DataIntegrityViolationException`)을 받아 처리하게 바뀌었다(일반 가입 409, 소셜은 기존 회원으로 다시 조회). **제약이 DB에 걸려야 이 처리가 동작한다.** 제약이 없으면 중복 행이 그대로 저장된다.
- 엔티티에 `@Column(unique = true)`를 붙이지 않은 이유: `ddl-auto` 설정에 따라 서버 시작 때 스키마가 바뀔 수 있어서, 스키마 변경은 사람이 확인하고 직접 실행한다.

## 1. 실행 전 중복 확인 (읽기 전용)
```sql
SELECT member_id, COUNT(*) AS cnt
FROM members
GROUP BY member_id
HAVING COUNT(*) > 1
LIMIT 50;
```
- 결과가 0건이면 2단계로 간다.
- 결과가 있으면 **제약 추가가 실패한다.** 중복 행마다 어느 쪽을 남길지(채팅·토큰 사용량 등 `member_key`를 참조하는 데이터가 어느 쪽에 붙어 있는지) 사람이 확인한 뒤 정리한다. 자동 삭제 SQL은 일부러 적지 않는다.

## 2. 제약 추가 (MySQL 8)
```sql
ALTER TABLE members ADD CONSTRAINT uq_members_member_id UNIQUE (member_id);
```
- 영향: 행을 바꾸지 않고 인덱스만 만든다. InnoDB 온라인 DDL로 쓰기를 막지 않지만, 행이 많으면 시간이 걸리므로 사용자가 적은 시간에 실행한다.
- 확인: `SHOW INDEX FROM members WHERE Key_name = 'uq_members_member_id';`

## 되돌리기
```sql
ALTER TABLE members DROP INDEX uq_members_member_id;
```

## 배포 순서
어느 쪽을 먼저 해도 데이터는 안전하다. 코드만 먼저 배포하면 지금과 같고(중복 가능), 제약만 먼저 걸면 동시 가입의 두 번째 요청이 예전 코드에서 일반 가입은 DB 오류 문구가 담긴 409, 소셜 로그인은 500으로 끝난다. 코드 배포 → 1단계 확인 → 2단계 실행을 권장한다.
