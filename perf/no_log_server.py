#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""对照实验：关闭访问日志的信令服务实例（仅压测用，不改生产脚本）。

为什么需要：
  参考实现每个请求都 print 一行访问日志（flush=True），会与业务线程争抢 GIL 与文件 IO。
  压力测试在 4 并发后吞吐反而下降，需要量化「日志」在拐点中的占比，
  才能判断优化优先级是「降噪日志」还是「换线程模型」。
"""

import importlib.util
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
SCRIPT = os.path.join(HERE, "..", "scripts", "signal-server.py")


def main():
    port = int(sys.argv[1]) if len(sys.argv) > 1 else 18788
    spec = importlib.util.spec_from_file_location("signal_server_nolog", SCRIPT)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    module.Handler.log_message = lambda self, fmt, *args: None
    server = module.LocalThreadingHTTPServer(("127.0.0.1", port), module.Handler)
    server.daemon_threads = True
    print("AirMirror signaling (no access log) on http://127.0.0.1:%d" % port, flush=True)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
