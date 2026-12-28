"""独立启动评测中心。显式加载控制端参数，不读取 Agent 的配置或源码。"""
import argparse
import os
from pathlib import Path
import re
import stat
import sys

ROOT = Path(__file__).resolve().parents[1]


def settings(file):
    """仅接受模板列出的普通键值，拒绝权限过宽、未知配置和多次定义。"""
    allowed = {line.partition('=')[0] for line in (ROOT/'.env.example').read_text().splitlines()
               if line.startswith('AQP_')}
    values = {}
    if file:
        info = file.lstat()
        if not stat.S_ISREG(info.st_mode) or info.st_mode & 0o077 or info.st_uid!=os.getuid():
            sys.exit('请使用当前账号拥有的普通配置文件，权限 600')
        for n, line in enumerate(file.read_text(encoding='utf-8').splitlines(),1):
            if not line.strip() or line.lstrip().startswith('#'):
                continue
            k, sep, v = line.partition('=')
            if not sep or k not in allowed or k in values:
                sys.exit(f'配置第 {n} 行的键重复或不支持')
            values[k] = v
    # 文件优先于同名变量。空值不得悄悄替换成另一个项目的凭据。
    for k in allowed:
        if k not in values and k in os.environ:
            values[k] = os.environ[k]
    for k in ('AQP_PORT','AQP_DB_PORT','AQP_AGENT_PORT','AQP_DB_USER','AQP_PASSWORD',
              'AQP_DB_PASSWORD','AQP_AGENT_USER','AQP_AGENT_PASSWORD','AQP_REVIEWER_PASSWORD',
              'AQP_RECEIPT_KEY','AQP_CHANNEL_KEY','AQP_ISOLATED_ENV','AQP_JUDGE_MODEL',
              'AQP_JUDGE_KEY','AQP_JUDGE_URL','AQP_BUILD'):
        if not values.get(k,'').strip():
            sys.exit('缺少 '+k)
    if not re.fullmatch('[0-9a-f]{64}',values['AQP_BUILD']):
        sys.exit('AQP_BUILD 应为实际 Agent 制品的完整 SHA-256')
    for k in ('AQP_PORT','AQP_DB_PORT','AQP_AGENT_PORT'):
        if not values[k].isascii() or not values[k].isdigit() or not 1<=int(values[k])<=65535:
            sys.exit(k+' 端口无效')
    if any(len(values[k])<16 or not values[k].isascii() for k in ('AQP_PASSWORD','AQP_REVIEWER_PASSWORD')):
        sys.exit('编辑和复核口令均需至少 16 位 ASCII')
    if values['AQP_PASSWORD']==values['AQP_REVIEWER_PASSWORD']:
        sys.exit('编辑和复核不能共用口令')
    if min(len(values[k]) for k in ('AQP_RECEIPT_KEY','AQP_CHANNEL_KEY'))<32 or values['AQP_RECEIPT_KEY']==values['AQP_CHANNEL_KEY']:
        sys.exit('请为回执和通道分别配置至少 32 字符的密钥')
    return values


def main():
    """从独立工程根目录选择唯一 JAR，启动前可只检查制品和配置格式。"""
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--env',type=Path,help='本地私有配置路径，每行 KEY=原值，不使用 shell 引号')
    parser.add_argument('--check',action='store_true',help='只校验静态启动条件')
    args = parser.parse_args()
    jars = list((ROOT/'target').glob('agent-eval-platform-*.jar'))
    if len(jars)!=1:
        sys.exit('请先打包并保证 target 中仅有一个评测服务 JAR')
    values = settings(args.env)
    if args.check:
        print('独立制品和必需配置已就绪，尚未连接数据库、Agent 或裁判')
        return
    # 不继承外部 Spring 配置和业务数据库凭据，避免连错历史库或启用模拟模式。
    env = {k:v for k,v in os.environ.items() if k in ('JAVA_HOME','HOME','PATH','LANG','TMPDIR','TZ')}
    env.update(values,AQP_SIMULATION='false')
    os.chdir(ROOT)
    os.execvpe('java',['java','-jar',str(jars[0])],env)


if __name__=='__main__':
    main()
