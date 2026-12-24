"""Run a historical packaging workflow for an explicitly selected version."""
import argparse
from pathlib import Path
import runpy
import sys


def main():
    parser = argparse.ArgumentParser(description="执行指定历史版本的本地发布流程")
    parser.add_argument("--version", choices=("1.4.0", "1.5.0", "1.6.0"), required=True)
    parser.add_argument("--build-dir", required=True, help="Android 构建目录")
    parser.add_argument("--pc-build-dir", required=True, help="Windows 发布目录")
    args = parser.parse_args()

    script = Path(__file__).with_name(f"发布{args.version}.py")
    sys.argv[1:] = ["--build-dir", args.build_dir, "--pc-build-dir", args.pc_build_dir]
    runpy.run_path(str(script), run_name="__main__")


if __name__ == "__main__":
    main()
