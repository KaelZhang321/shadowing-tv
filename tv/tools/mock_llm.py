#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""本地 OpenAI 兼容 Mock LLM（仅用于验证服务端 /api/ai 代理链路，不代表真实模型质量）。

用法： python3 tools/mock_llm.py --port 8790
POST /v1/chat/completions  {model, messages:[{role,content}...]} → {choices:[{message:{role,content}}], usage}
按用户提示词里是否包含「单词：」返回 5 段单词讲解，否则返回 5 段整句讲解；每次生成带序号便于 e2e 断言。
"""
import argparse
import json
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

CALLS = {'n': 0}


class Handler(BaseHTTPRequestHandler):
    protocol_version = 'HTTP/1.1'

    def log_message(self, fmt, *args):
        pass

    def _send(self, code, obj):
        body = json.dumps(obj, ensure_ascii=False).encode('utf-8')
        self.send_response(code)
        self.send_header('Content-Type', 'application/json; charset=utf-8')
        self.send_header('Content-Length', str(len(body)))
        self.end_headers()
        try:
            self.wfile.write(body)
        except Exception:
            pass

    def do_GET(self):
        if self.path.rstrip('/') == '/v1/models':
            self._send(200, {'object': 'list', 'data': [{'id': 'mock-shadow-tutor', 'object': 'model'}]})
        elif self.path.rstrip('/') == '/stats':
            self._send(200, CALLS)
        elif self.path.rstrip('/') == '/health':
            self._send(200, {'ok': True, 'service': 'mock-llm', 'calls': CALLS['n']})
        else:
            self._send(404, {'error': 'not found'})

    def do_POST(self):
        if self.path.rstrip('/') != '/v1/chat/completions':
            self._send(404, {'error': 'not found'})
            return
        auth = self.headers.get('Authorization') or ''
        if not auth.startswith('Bearer ') or len(auth) < 12:
            self._send(401, {'error': {'message': 'missing bearer key'}})
            return
        try:
            n = int(self.headers.get('Content-Length') or 0)
            req = json.loads(self.rfile.read(n).decode('utf-8', 'replace'))
        except Exception:
            self._send(400, {'error': {'message': 'bad json'}})
            return
        msgs = req.get('messages') or []
        user = ''
        for m in msgs:
            if isinstance(m, dict) and m.get('role') == 'user':
                user = str(m.get('content') or '')
        CALLS['n'] += 1
        seq = CALLS['n']
        model = str(req.get('model') or 'mock-shadow-tutor')
        if '单词：' in user:
            lines = [str(m.get('content') or '') for m in msgs if isinstance(m, dict)]
            word = ''
            for ln in '\n'.join(lines).split('\n'):
                if ln.startswith('单词：'):
                    word = ln[3:].split('（')[0].strip()
                    break
            content = (
                '① 词义与词性：n. 词义（Mock LLM 生成 #%d · %s）\n'
                '② 词根词缀：词根 + 后缀（Mock 示例拆解）\n'
                '③ 记忆方法：把「%s」和一个常用搭配绑在一起记（Mock）\n'
                '④ 同根 / 形近词：同族词示例（Mock）\n'
                '⑤ 跟读提示：实词重读、元音拉满，先 0.8x 再 1.0x（Mock）'
            ) % (seq, word or 'word', word or 'word')
        else:
            content = (
                '① 整句与逐词直译：这是 Mock LLM 给出的整句直译（#%d），只帮助抓大意\n'
                '② 意群切分：按主语 / 谓语 / 状语分三块换气（Mock）\n'
                '③ 关键词：关键词释义与词根记忆点（Mock）\n'
                '④ 语流音变：连读、弱读，按字幕预标提示（Mock）\n'
                '⑤ 跟读建议：先听一遍意群，再同步朗读，重音落在实词上（Mock）'
            ) % seq
        self._send(200, {
            'id': 'mock-%d' % seq,
            'object': 'chat.completion',
            'created': int(time.time()),
            'model': model,
            'choices': [{'index': 0, 'message': {'role': 'assistant', 'content': content}, 'finish_reason': 'stop'}],
            'usage': {'prompt_tokens': max(1, len(user) // 2), 'completion_tokens': len(content) // 2,
                      'total_tokens': max(1, len(user) // 2) + len(content) // 2},
        })


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--host', default='127.0.0.1')
    ap.add_argument('--port', type=int, default=8790)
    args = ap.parse_args()
    srv = ThreadingHTTPServer((args.host, args.port), Handler)
    srv.daemon_threads = True
    print('mock-llm listening on http://%s:%d/v1' % (args.host, args.port), flush=True)
    try:
        srv.serve_forever()
    except KeyboardInterrupt:
        pass


if __name__ == '__main__':
    main()
