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
    private final java.util.Set<String> revokedIds;
    private final String project;
    private final String keyId;
    private final java.util.Map<String,SecretKeySpec> readable;
    private final SecureRandom random=new SecureRandom();

    /**
     * 校验专用的静态存储密钥，旧协议无需配置。
     * @param env 当前部署的独立密钥和项目授权
     */
    public AicsArchive(Environment env) {
        revokedIds=java.util.Arrays.stream(env.getProperty("AQP_AICS_REVOKED_STORAGE_IDS","").split(","))
                .map(String::strip).filter(id->!id.isEmpty()).collect(java.util.stream.Collectors.toUnmodifiableSet());
        keyId=env.getProperty("AQP_AICS_STORAGE_KEY_ID","initial");
        project=env.getProperty("AQP_AICS_PROJECT_KEY","");
        if (!EvaluationWire.PROTOCOL.equals(env.getProperty("AQP_AGENT_PROTOCOL"))) {
            key=null;
            readable=java.util.Map.of();
            return;
        }
        String text=env.getProperty("AQP_AICS_STORAGE_KEY","");
        byte[] raw=Base64.getDecoder().decode(text);
        if (raw.length!=32 || project.isBlank() || text.equals(env.getProperty("AQP_AICS_CHANNEL"))
                || java.util.Arrays.equals(raw,Base64.getDecoder().decode(env.getProperty("AQP_AICS_SIGNING_KEY",""))))
            throw new IllegalArgumentException("必须配置独立的客服原件存储密钥和项目");
        key=new SecretKeySpec(raw,"AES");
        var keys=new java.util.HashMap<String,SecretKeySpec>();
        keys.put(keyId,key);
        var priorId=env.getProperty("AQP_AICS_PREVIOUS_STORAGE_KEY_ID","");
        var prior=env.getProperty("AQP_AICS_PREVIOUS_STORAGE_KEY","");
        if (!keyId.matches("[a-zA-Z0-9._-]{1,64}") || priorId.isBlank()!=prior.isBlank()
                || priorId.equals(keyId)) throw new IllegalArgumentException("存储密钥代次错误");
        if (!prior.isBlank()) {
            byte[] bytes=Base64.getDecoder().decode(prior);
            if (bytes.length!=32 || java.util.Arrays.equals(bytes,raw)
                    || !priorId.matches("[a-zA-Z0-9._-]{1,64}") || prior.equals(env.getProperty("AQP_AICS_CHANNEL")))
                throw new IllegalArgumentException("历史存储密钥无效");
            keys.put(priorId,new SecretKeySpec(bytes,"AES"));
        }
        for (String signing:new String[]{"AQP_AICS_SIGNING_KEY","AQP_AICS_PREVIOUS_SIGNING_KEY"}) {
            byte[] material=Base64.getDecoder().decode(env.getProperty(signing,""));
            if (keys.values().stream().anyMatch(k->java.util.Arrays.equals(k.getEncoded(),material)))
                throw new IllegalArgumentException("签名和存储密钥不得复用");
        }
        for (String revoked:env.getProperty("AQP_AICS_REVOKED_STORAGE_IDS","").split(",")) keys.remove(revoked.strip());
        if (!keys.containsKey(keyId)) throw new IllegalArgumentException("当前存储密钥已撤销");
        readable=java.util.Map.copyOf(keys);
    }

    /**
     * 持久化的 JSON 信封。原答与签名材料都包含在认证密文中。
     * @param nonce 本次写入独立生成的随机数
     * @param id 存储密钥代次，无代次旧件仅匹配 initial
     * @param ciphertext 包含认证标签的密文
     */
    public record Envelope(String id,String nonce,String ciphertext) {}

    /**
     * 绑定项目、协议和试次，防止跨试次复用密文。
     * @param selected 按代次选取的密钥
     * @param mode 加密或解密
     * @param trial 原始试次编号
     * @param nonce 当前密文随机数
     * @return 已初始化的密码实例
     * @throws GeneralSecurityException 密钥或参数无效
     */
    private Cipher cipher(SecretKeySpec selected,int mode,String trial,byte[] nonce) throws GeneralSecurityException {
        if (selected==null || nonce.length!=12) throw new GeneralSecurityException();
        var cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode,selected,new GCMParameterSpec(128,nonce));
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
            byte[] data=cipher(key,Cipher.ENCRYPT_MODE,trial,nonce)
                    .doFinal(PlanCodec.encode(reply).getBytes(StandardCharsets.UTF_8));
            return PlanCodec.encode(new Envelope(keyId,Base64.getEncoder().encodeToString(nonce),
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
            String id=envelope.id()==null?"initial":envelope.id();
            if (!readable.containsKey(id)) throw conflict(revokedIds.contains(id)?"KEY_REVOKED":"KEY_RETIRED");
            byte[] data=cipher(readable.get(id),Cipher.DECRYPT_MODE,trial,decoder.decode(envelope.nonce()))
                    .doFinal(decoder.decode(envelope.ciphertext()));
            return PlanCodec.decode(new String(data,StandardCharsets.UTF_8),AgentReply.class);
        } catch (com.ai.aqp.exception.EvaluationException unavailable) {
            throw unavailable;
        } catch (GeneralSecurityException | RuntimeException failure) {
            throw conflict("客服原件不可读取");
        }
    }
}
