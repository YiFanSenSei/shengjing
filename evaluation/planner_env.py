"""The test JVMs need build settings, never relay or model credentials."""
import os


def java_env():
    return {name: value for name, value in os.environ.items()
            if name.upper() not in {"SHENGJING_RELAY_TOKEN", "CREDENTIALS_DIRECTORY"}
            and not name.upper().endswith(("_API_KEY", "_API_TOKEN"))}
