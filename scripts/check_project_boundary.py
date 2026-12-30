"""对同一真实资源核对项目声明、冲突声明和重复声明，只读访问本机服务。"""
import http.client
import os
import uuid
from getpass import getpass

from check_execution import Workbench


def check(client):
    """以认证成员实际所属项目为准。空项目只检查工作台，非空项目再检查原批次和报告。"""
    project = client.api('workflow')['member']['project']
    other = str(uuid.uuid4())
    assert project and project != other
    paths = ['workflow']
    rows = client.api('console/history?limit=1')['items']
    if rows:
        run = rows[0]['id']
        paths.extend(['runs/' + run, 'workflow/reports/' + run])
    for path in paths:
        for values, expected in [([project], 200), ([other], 403), ([project, other], 403),
                                 ([other, project], 403), ([project, project], 403)]:
            # 不用普通字典发送重复字段，避免客户端合并后遗漏服务端只读首值的错误。
            conn = http.client.HTTPConnection('127.0.0.1', client.port, timeout=30)
            try:
                conn.putrequest('GET', '/aqp/v1/' + path)
                conn.putheader('Authorization', client.auth)
                for value in values:
                    conn.putheader('X-AQP-Project', value)
                conn.endheaders()
                res = conn.getresponse()
                body = res.read()
                assert res.status == expected, (path, expected, res.status)
                if expected == 403:
                    assert not body, '拒绝响应不应附带项目数据'
            finally:
                conn.close()
    print(f'已核对 {len(paths)} 个入口的项目一致性和重复声明，仅覆盖当前项目')


if __name__ == '__main__':
    check(Workbench(int(os.environ['AQP_PORT']), 'evaluator', getpass('评测员口令：')))
