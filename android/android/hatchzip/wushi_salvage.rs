//! wushiZIP's read-only recovery entry point. Upstream's destructive storage and journal stay unchanged.
use jni::EnvUnowned;
use jni::errors::ThrowRuntimeExAndDefault;
use jni::objects::{JClass, JString};
use serde_json::json;
use std::path::Path;

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_wushizip_core_HatchRecovery_salvage<'caller>(
    mut env: EnvUnowned<'caller>,
    _class: JClass<'caller>,
    source: JString<'caller>,
    destination: JString<'caller>,
) -> JString<'caller> {
    env.with_env(|env| -> jni::errors::Result<_> {
        let source = source.try_to_string(env)?;
        let destination = destination.try_to_string(env)?;
        let answer = match hatchzip_core::salvage::salvage_zip(
            Path::new(&source), Some(Path::new(&destination)), 64 * 1024 * 1024,
        ) {
            Ok(report) => json!({
                "ok": {
                    "files": report.files, "bytes": report.bytes, "complete": report.complete(),
                    "lost": report.lost.iter().map(|item| item.line()).collect::<Vec<_>>()
                }
            }),
            Err(error) => json!({"err": {"message": format!("{error:#}")}}),
        };
        JString::from_str(env, answer.to_string())
    }).resolve::<ThrowRuntimeExAndDefault>()
}
