package com.example.entitycom.converter;

import org.junit.jupiter.api.Test;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

// 테스트 키는 build.gradle의 test 작업에서 넣는다(0으로 채운 32바이트)
class AesEncryptConverterTest {

    private final AesEncryptConverter converter = new AesEncryptConverter();

    @Test
    void 키가_없으면_시작을_막는다() {
        assertThatThrownBy(() -> AesEncryptConverter.parseV2Key(null)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> AesEncryptConverter.parseV2Key("  ")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void 키가_32바이트가_아니거나_base64가_아니면_막는다() {
        String key16 = Base64.getEncoder().encodeToString(new byte[16]);
        assertThatThrownBy(() -> AesEncryptConverter.parseV2Key(key16)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> AesEncryptConverter.parseV2Key("not base64!")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void 저장은_항상_v2이고_같은_평문도_매번_IV가_다르다() {
        String a = converter.convertToDatabaseColumn("안녕하세요");
        String b = converter.convertToDatabaseColumn("안녕하세요");

        assertThat(a).startsWith("v2:");
        assertThat(a).isNotEqualTo(b);
        assertThat(converter.convertToEntityAttribute(a)).isEqualTo("안녕하세요");
    }

    @Test
    void 예전_방식으로_저장된_값과_암호화_전_평문은_그대로_읽힌다() throws Exception {
        // legacy 기본 키·IV로 만든 값을 읽을 수 있는지 본다(환경변수로 legacy 키를 바꾼 PC에서는 건너뜀)
        assumeTrue(System.getenv("CHAT_ENCRYPT_KEY") == null && System.getenv("CHAT_ENCRYPT_IV") == null);
        Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
        cipher.init(Cipher.ENCRYPT_MODE,
                new SecretKeySpec(Arrays.copyOf("JoGptDefaultKey1234567890123456".getBytes(StandardCharsets.UTF_8), 32), "AES"),
                new IvParameterSpec("JoGptDefaultIV12".getBytes(StandardCharsets.UTF_8)));
        String legacy = Base64.getEncoder().encodeToString(cipher.doFinal("hello".getBytes(StandardCharsets.UTF_8)));

        assertThat(converter.convertToEntityAttribute(legacy)).isEqualTo("hello");
        assertThat(converter.convertToEntityAttribute("평문 그대로")).isEqualTo("평문 그대로");
    }

    @Test
    void base64가_아니거나_블록_길이가_안_맞는_값은_평문으로_보고_그대로_돌려준다() {
        assertThat(converter.convertToEntityAttribute("google_1234567890")).isEqualTo("google_1234567890"); // '_'는 base64 문자가 아님
        assertThat(converter.convertToEntityAttribute("abc")).isEqualTo("abc");                             // base64 길이 아님
        assertThat(converter.convertToEntityAttribute("aGVsbG8=")).isEqualTo("aGVsbG8=");                   // base64지만 5바이트
        assertThat(converter.convertToEntityAttribute("")).isEqualTo("");
    }

    @Test
    void legacy_암호문_모양인데_키가_달라_풀리지_않으면_암호문을_돌려주지_않고_실패한다() throws Exception {
        assumeTrue(System.getenv("CHAT_ENCRYPT_KEY") == null && System.getenv("CHAT_ENCRYPT_IV") == null);
        // 다른 키로 암호화한 값 = 운영에서 CHAT_ENCRYPT_KEY가 바뀐 상황
        Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
        cipher.init(Cipher.ENCRYPT_MODE,
                new SecretKeySpec(Arrays.copyOf("AnotherKeyAnotherKeyAnotherKey12".getBytes(StandardCharsets.UTF_8), 32), "AES"),
                new IvParameterSpec("JoGptDefaultIV12".getBytes(StandardCharsets.UTF_8)));
        String otherKey = Base64.getEncoder().encodeToString(cipher.doFinal("hello world, this is secret".getBytes(StandardCharsets.UTF_8)));

        assertThatThrownBy(() -> converter.convertToEntityAttribute(otherKey))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("legacy");
    }

    @Test
    void 위변조된_v2_값은_실패한다() {
        String enc = converter.convertToDatabaseColumn("secret");
        byte[] raw = Base64.getDecoder().decode(enc.substring(3));
        raw[raw.length - 1] ^= 1;
        String tampered = "v2:" + Base64.getEncoder().encodeToString(raw);

        assertThatThrownBy(() -> converter.convertToEntityAttribute(tampered)).isInstanceOf(IllegalStateException.class);
    }
}
