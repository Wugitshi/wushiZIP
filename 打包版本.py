from pathlib import Path
import runpy
runpy.run_path(str(Path(__file__).with_name('发布1.6.0.py')), run_name='__main__')
