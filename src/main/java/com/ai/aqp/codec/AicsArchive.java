package com.ai.aqp.codec;

import com.ai.aqp.client.AgentReply;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import static com.ai.aqp.exception.EvaluationException.conflict;

/** 客服原答的控制库加密边界。仅在当前项目和原试次内打开，密钥与传输凭证独立。 */
@Component
public class AicsArchive {
    private final SecretKeySpec key;
    private final String project;
    private final SecureRandom random=new SecureRandom();

    /**
     * 校验专用的静态存储密钥，旧协议无需配置。
     * @param env 当前部署的独立密钥和项目授权
     */
    public AicsArchive(Environment env) {
        project=env.getProperty("AQP_AICS_PROJECT_KEY","");
        if (!EvaluationWire.PROTOCOL.equals(env.getProperty("AQP_AGENT_PROTOCOL"))) {
            key=null;
            return;
        }
        String text=env.getProperty("AQP_AICS_STORAGE_KEY","");
        byte[] raw=Base64.getDecoder().decode(text);
        if (raw.length!=32 || project.isBlank() || text.equals(env.getProperty("AQP_AICS_CHANNEL"))
                || java.util.Arrays.equals(raw,Base64.getDecoder().decode(env.getProperty("AQP_AICS_SIGNING_KEY",""))))
            throw new IllegalArgumentException("必须配置独立的客服原件存储密钥和项目");
        key=new SecretKeySpec(raw,"AES");
    }

    /**
     * 持久化的 JSON 信封。原答与签名材料都包含在认证密文中。
     * @param nonce 本次写入独立生成的随机数
     * @param ciphertext 包含认证标签的密文
     */
    public record Envelope(String nonce,String ciphertext) {}

    /**
     * 绑定项目、协议和试次，防止跨试次复用密文。
     * @param mode 加密或解密
     * @param trial 原始试次编号
     * @param nonce 当前密文随机数
     * @return 已初始化的密码实例
     * @throws GeneralSecurityException 密钥或参数无效
     */
    private Cipher cipher(int mode,String trial,byte[] nonce) throws GeneralSecurityException {
        if (key==null || nonce.length!=12) throw new GeneralSecurityException();
        var cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode,key,new GCMParameterSpec(128,nonce));
        cipher.updateAAD((EvaluationWire.PROTOCOL+"/"+project+"/"+trial).getBytes(StandardCharsets.UTF_8));
        return cipher;
    }

    /**
     * 原答加密后才能写入执行日志。
     * @param trial 原试次编号
     * @param reply 完整答复或错误类别
     * @return 可直接保存至 JSON 列的信封
     */
    public String seal(String trial,AgentReply reply) {
        try {
            byte[] nonce=new byte[12];
            random.nextBytes(nonce);
            byte[] data=cipher(Cipher.ENCRYPT_MODE,trial,nonce)
                    .doFinal(PlanCodec.encode(reply).getBytes(StandardCharsets.UTF_8));
            return PlanCodec.encode(new Envelope(Base64.getEncoder().encodeToString(nonce),
                    Base64.getEncoder().encodeToString(data)));
        } catch (GeneralSecurityException failure) {
            throw conflict("客服原件加密失败");
        }
    }

    /**
     * 解密仅恢复原答，后续依旧必须验证签名和时效。禁止尝试明文回退。
     * @param trial 原试次编号
     * @param raw 已存 JSON 信封
     * @return 完整答复
     */
    public AgentReply open(String trial,String raw) {
        try {
            var envelope=PlanCodec.decode(raw,Envelope.class);
            var decoder=Base64.getDecoder();
            byte[] data=cipher(Cipher.DECRYPT_MODE,trial,decoder.decode(envelope.nonce()))
                    .doFinal(decoder.decode(envelope.ciphertext()));
            return PlanCodec.decode(new String(data,StandardCharsets.UTF_8),AgentReply.class);
        } catch (GeneralSecurityException | RuntimeException failure) {
            throw conflict("客服原件不可读取");
        }
    }
}
