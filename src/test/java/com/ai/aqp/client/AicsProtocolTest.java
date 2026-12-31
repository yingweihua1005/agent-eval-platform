package com.ai.aqp.client;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static com.ai.aqp.client.AicsProtocol.Decision.*;
import static com.ai.aqp.client.AicsProtocol.decide;

/** 仅用协议输入验证受理与错误分流，不调用问答。 */
class AicsProtocolTest {
    /** 同一个容量码的三个受理结果不可互换，成功正文和头矛盾须核账。 */
    @Test
    void admission() {
        assertEquals(RECONCILE,decide(503,"AICS-2003",null,true));
        assertEquals(ACCEPTED,decide(503,"AICS-2003","ACCEPTED",true));
        assertEquals(NOT_ACCEPTED,decide(503,"AICS-2003","NOT_ACCEPTED",true));
        assertEquals(RECONCILE,decide(200,"AICS-0000","NOT_ACCEPTED",true));
        assertEquals(RECONCILE,decide(503,"AICS-0000","NOT_ACCEPTED",true));
        assertEquals(CONFIG_DRIFT,decide(409,"AICS-2101","NOT_ACCEPTED",true));
        assertEquals(CONFLICT,decide(409,"AICS-2102","UNKNOWN",true));
    }

    /** 只有只读身份过期允许续登。 */
    @Test
    void readFailure() {
        assertEquals(RELOGIN,decide(401,"AICS-1002",null,false));
        assertEquals(RECONCILE,decide(401,"AICS-1002",null,true));
        assertEquals(REVOKED,decide(403,"AICS-1003",null,false));
        assertEquals(EXPIRED,decide(410,"AICS-2103",null,false));
        assertEquals(RETRY,decide(404,"AICS-1004",null,false));
        assertEquals(RETRY,decide(202,"AICS-0000",null,false));
        assertEquals(EXPIRED,decide(410,"AICS-2103","UNKNOWN",true));
    }
}
