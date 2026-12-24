//! JNI transport only. Kotlin supplies bounded temporary files and consumes rows
//! directly into its SQLite transaction, without building a second catalogue on the JVM.
use crate::Error;
use jni::{
    JNIEnv,
    objects::{JObject, JString, JValue},
    sys::{jint, jstring},
};

enum Failure {
    Core(Error),
    Jni(jni::errors::Error),
}
impl From<Error> for Failure {
    fn from(e: Error) -> Self {
        Self::Core(e)
    }
}
impl From<jni::errors::Error> for Failure {
    fn from(e: jni::errors::Error) -> Self {
        Self::Jni(e)
    }
}
type Result<T> = std::result::Result<T, Failure>;

fn call<T: Default>(env: &mut JNIEnv, f: impl FnOnce(&mut JNIEnv) -> Result<T>) -> T {
    let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| f(env)));
    let message = match result {
        Ok(Ok(value)) => return value,
        Ok(Err(Failure::Jni(jni::errors::Error::JavaException))) => return T::default(),
        Ok(Err(Failure::Core(Error::InvalidAddress))) => "Vérifiez le serveur et les identifiants.",
        Ok(Err(Failure::Core(Error::InvalidPlaylist))) => "Le fichier doit être une playlist M3U.",
        Ok(Err(Failure::Core(Error::EmptyPlaylist))) => "Aucun titre lisible dans cette source.",
        Ok(Err(Failure::Core(Error::LocalHls))) => {
            "Pour un flux HLS, utilisez l’adresse web du manifeste."
        }
        _ => "Réponse de catalogue inattendue.",
    };
    if env.exception_check().unwrap_or(true) {
        return T::default();
    }
    let _ = env.throw_new("app/trame/player/SourceError", message);
    T::default()
}

fn text(env: &mut JNIEnv, value: &JString) -> Result<String> {
    Ok(env.get_string(value)?.into())
}

fn reader(fd: jint) -> Result<std::io::BufReader<std::fs::File>> {
    use std::os::fd::BorrowedFd;
    if fd < 0 {
        return Err(Error::InvalidResponse.into());
    }
    // Kotlin keeps the descriptor open until the JNI call returns.
    let owned = unsafe { BorrowedFd::borrow_raw(fd) }
        .try_clone_to_owned()
        .map_err(|_| Error::InvalidResponse)?;
    Ok(std::io::BufReader::with_capacity(
        64 * 1024,
        std::fs::File::from(owned),
    ))
}

#[unsafe(no_mangle)]
extern "system" fn Java_app_trame_player_NativeCore_catalogFormats(
    mut env: JNIEnv,
    _: JObject,
    label: JString,
) -> jstring {
    call(&mut env, |env| {
        let path = crate::catalog_groups::formats(&text(env, &label)?).join("\n");
        Ok(env.new_string(path)?.into_raw())
    })
}

#[unsafe(no_mangle)]
extern "system" fn Java_app_trame_player_NativeCore_catalogGroup(
    mut env: JNIEnv,
    _: JObject,
    label: JString,
) -> jstring {
    call(&mut env, |env| {
        let path = crate::catalog_groups::organize(&text(env, &label)?);
        Ok(env.new_string(path)?.into_raw())
    })
}

#[unsafe(no_mangle)]
extern "system" fn Java_app_trame_player_NativeCore_login(
    mut env: JNIEnv,
    _: JObject,
    server: JString,
    user: JString,
    password: JString,
    kind: JString,
) -> jstring {
    call(&mut env, |env| {
        let url = crate::xtream_login(
            &text(env, &server)?,
            &text(env, &user)?,
            &text(env, &password)?,
            &text(env, &kind)?,
        )?;
        Ok(env.new_string(url.as_str())?.into_raw())
    })
}

#[unsafe(no_mangle)]
extern "system" fn Java_app_trame_player_NativeCore_endpoints(
    mut env: JNIEnv,
    _: JObject,
    login: JString,
) -> jstring {
    call(&mut env, |env| {
        let urls = crate::xtream_endpoints(&text(env, &login)?)?;
        let json = serde_json::to_string(&urls).map_err(|_| Error::InvalidResponse)?;
        Ok(env.new_string(json)?.into_raw())
    })
}

// Stable values shared with the Android library database.
fn category(kind: crate::MediaKind) -> jint {
    match kind {
        crate::MediaKind::Live => 1,
        crate::MediaKind::Movies => 2,
        crate::MediaKind::Series => 3,
    }
}

#[unsafe(no_mangle)]
extern "system" fn Java_app_trame_player_NativeCore_legacyCategory(
    mut env: JNIEnv,
    _: JObject,
    address: JString,
) -> jint {
    call(&mut env, |env| {
        Ok(url::Url::parse(&text(env, &address)?)
            .map(|url| category(crate::playlist::kind_for_url(&url)))
            .unwrap_or_default())
    })
}

const BATCH_CAPACITY: usize = 256;

struct Batcher {
    items: Vec<crate::MediaItem>,
}

impl Batcher {
    fn new() -> Self {
        Self {
            items: Vec::with_capacity(BATCH_CAPACITY),
        }
    }

    fn clear(&mut self) {
        self.items.clear();
    }

    fn push(
        &mut self,
        env: &mut JNIEnv,
        sink: &JObject,
        item: crate::MediaItem,
    ) -> std::result::Result<(), Error> {
        self.items.push(item);
        if self.items.len() >= BATCH_CAPACITY {
            self.flush(env, sink)?;
        }
        Ok(())
    }

    fn flush(&mut self, env: &mut JNIEnv, sink: &JObject) -> std::result::Result<(), Error> {
        if self.items.is_empty() {
            return Ok(());
        }
        let n = self.items.len();
        let n_i32 = n as i32;
        let drained: Vec<crate::MediaItem> = self.items.drain(..).collect();
        env.with_local_frame(32, |env| -> jni::errors::Result<()> {
            let string_cls = env.find_class("java/lang/String")?;
            let urls = env.new_object_array(n_i32, &string_cls, JObject::null())?;
            let titles = env.new_object_array(n_i32, &string_cls, JObject::null())?;
            let groups = env.new_object_array(n_i32, &string_cls, JObject::null())?;
            let tvg_ids = env.new_object_array(n_i32, &string_cls, JObject::null())?;
            let posters = env.new_object_array(n_i32, &string_cls, JObject::null())?;
            let facets = env.new_object_array(n_i32, &string_cls, JObject::null())?;
            let plots = env.new_object_array(n_i32, &string_cls, JObject::null())?;

            let mut cat_flags = Vec::with_capacity(n);
            let mut years = Vec::with_capacity(n);
            let mut added = Vec::with_capacity(n);
            let mut ratings = Vec::with_capacity(n);

            for (i, item) in drained.into_iter().enumerate() {
                let idx = i as i32;
                let url = env.new_string(item.url.as_str())?;
                env.set_object_array_element(&urls, idx, &url)?;
                env.delete_local_ref(url)?;

                let title = env.new_string(item.name)?;
                env.set_object_array_element(&titles, idx, &title)?;
                env.delete_local_ref(title)?;

                let group = env.new_string(item.group)?;
                env.set_object_array_element(&groups, idx, &group)?;
                env.delete_local_ref(group)?;

                if let Some(id) = item.tvg_id {
                    let value = env.new_string(id)?;
                    env.set_object_array_element(&tvg_ids, idx, &value)?;
                    env.delete_local_ref(value)?;
                }
                if let Some(p) = item.poster_url {
                    let poster = env.new_string(p.as_str())?;
                    env.set_object_array_element(&posters, idx, &poster)?;
                    env.delete_local_ref(poster)?;
                }

                let facet_str = env.new_string(item.facets.join("\n"))?;
                env.set_object_array_element(&facets, idx, &facet_str)?;
                env.delete_local_ref(facet_str)?;

                if let Some(p) = item.plot {
                    let plot = env.new_string(p)?;
                    env.set_object_array_element(&plots, idx, &plot)?;
                    env.delete_local_ref(plot)?;
                }

                cat_flags.push(category(item.kind) | if item.opens_episodes { 0x100 } else { 0 });
                years.push(i32::from(item.year.unwrap_or(0)));
                added.push(item.added.unwrap_or(0));
                ratings.push(item.rating.unwrap_or(0.0));
            }

            let cat_arr = env.new_int_array(n_i32)?;
            env.set_int_array_region(&cat_arr, 0, &cat_flags)?;
            let year_arr = env.new_int_array(n_i32)?;
            env.set_int_array_region(&year_arr, 0, &years)?;
            let added_arr = env.new_long_array(n_i32)?;
            env.set_long_array_region(&added_arr, 0, &added)?;
            let rating_arr = env.new_float_array(n_i32)?;
            env.set_float_array_region(&rating_arr, 0, &ratings)?;

            env.call_method(
                sink,
                "batch",
                "([Ljava/lang/String;[Ljava/lang/String;[Ljava/lang/String;[Ljava/lang/String;[Ljava/lang/String;[Ljava/lang/String;[Ljava/lang/String;[I[I[J[FI)V",
                &[
                    (&urls).into(),
                    (&titles).into(),
                    (&groups).into(),
                    (&posters).into(),
                    (&facets).into(),
                    (&plots).into(),
                    (&tvg_ids).into(),
                    (&cat_arr).into(),
                    (&year_arr).into(),
                    (&added_arr).into(),
                    (&rating_arr).into(),
                    JValue::Int(n_i32),
                ],
            )?;
            Ok(())
        })
        .map_err(|_| Error::InvalidResponse)
    }
}

#[unsafe(no_mangle)]
extern "system" fn Java_app_trame_player_NativeCore_playlist(
    mut env: JNIEnv,
    _: JObject,
    origin: JString,
    name: JString,
    input: jint,
    sink: JObject,
) {
    call(&mut env, |env| {
        let origin = text(env, &origin)?;
        let name = text(env, &name)?;
        let mut batcher = Batcher::new();
        crate::playlist::visit(reader(input)?, &origin, &name, |item, manifest| {
            if manifest {
                batcher.clear();
                env.call_method(&sink, "reset", "()V", &[])
                    .map_err(|_| Error::InvalidResponse)?;
            }
            batcher.push(env, &sink, item)
        })?;
        batcher.flush(env, &sink)?;
        Ok(())
    })
}

#[unsafe(no_mangle)]
extern "system" fn Java_app_trame_player_NativeCore_catalog(
    mut env: JNIEnv,
    _: JObject,
    login: JString,
    streams: jint,
    groups: jint,
    sink: JObject,
) {
    call(&mut env, |env| {
        let server = crate::xtream::Server::from_login(&text(env, &login)?)?;
        let mut batcher = Batcher::new();
        server.visit_catalog(
            server.kind,
            serde_json::Deserializer::from_reader(reader(streams)?),
            serde_json::Deserializer::from_reader(reader(groups)?),
            |item| batcher.push(env, &sink, item),
        )?;
        batcher.flush(env, &sink)?;
        Ok(())
    })
}

#[unsafe(no_mangle)]
extern "system" fn Java_app_trame_player_NativeCore_episodes(
    mut env: JNIEnv,
    _: JObject,
    endpoint: JString,
    input: jint,
) -> jstring {
    call(&mut env, |env| {
        let episodes = crate::xtream::episodes_from_reader(&text(env, &endpoint)?, reader(input)?)?;
        let json = serde_json::to_string(&episodes).map_err(|_| Error::InvalidResponse)?;
        Ok(env.new_string(json)?.into_raw())
    })
}
