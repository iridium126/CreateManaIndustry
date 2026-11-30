use std::ffi::{c_char, c_void};
use std::mem::{align_of, size_of};
use std::ptr::null_mut;

use jni::JNIEnv;
use jni::objects::{JClass, JString};
use jni::sys::{jboolean, jint, jlong, jstring};
use rapier3d::geometry::ShapeType;
use rapier3d::prelude::{Group, InteractionGroups, InteractionTestMode};

use crate::groups::LEVEL_GROUP;
use crate::scene::{LevelColliderID, PhysicsScene};

const TERRAIN: Group = Group::GROUP_3;
const LIFTING_SUBLEVEL: Group = Group::GROUP_4;
const STATIC_TERRAIN_GROUP: InteractionGroups = InteractionGroups::new(
    TERRAIN,
    LEVEL_GROUP.filter.union(TERRAIN),
    InteractionTestMode::Or,
);
const IGNORE_STATIC_TERRAIN_GROUP: InteractionGroups = InteractionGroups::new(
    LIFTING_SUBLEVEL,
    LEVEL_GROUP.filter.union(LIFTING_SUBLEVEL),
    InteractionTestMode::Or,
);

type Module = *mut c_void;

#[link(name = "kernel32")]
unsafe extern "system" {
    fn GetCurrentProcess() -> *mut c_void;
    fn K32EnumProcessModules(
        process: *mut c_void, modules: *mut Module, buffer_bytes: u32, needed_bytes: *mut u32,
    ) -> i32;
    fn GetProcAddress(
        module: Module, name: *const c_char,
    ) -> Option<unsafe extern "system" fn() -> isize>;
    fn GetModuleFileNameW(module: Module, name: *mut u16, size: u32) -> u32;
}

/// Identify the loaded image before Java approves its fingerprint and lends us a scene.
fn loaded_rapier_path() -> Option<String> {
    const MODULE_BYTES: usize = size_of::<Module>();
    let mut modules = vec![null_mut(); 256];
    let count = loop {
        let buffer_bytes = (modules.len() * MODULE_BYTES) as u32;
        let mut needed = 0;
        // The current-process pseudo handle and the caller-owned buffers last for this call.
        if unsafe {
            K32EnumProcessModules(GetCurrentProcess(), modules.as_mut_ptr(), buffer_bytes, &mut needed)
        } == 0 || needed as usize > 16_384 * MODULE_BYTES
        {
            return None;
        }
        let count = needed as usize / MODULE_BYTES;
        if count <= modules.len() {
            break count;
        }
        modules.resize(count, null_mut());
    };

    let init = c"Java_dev_ryanhcode_sable_physics_impl_rapier_Rapier3D_initialize";
    let mut candidates = modules[..count].iter().copied().filter(|module| {
        !module.is_null() && unsafe { GetProcAddress(*module, init.as_ptr()) }.is_some()
    });
    let module = candidates.next()?;
    if candidates.next().is_some() {
        return None;
    }

    let mut path = vec![0; 32_768];
    let len = unsafe { GetModuleFileNameW(module, path.as_mut_ptr(), path.len() as u32) } as usize;
    if len == 0 || len == path.len() {
        return None;
    }
    String::from_utf16(&path[..len]).ok()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_iridium126_createmanaindustry_content_allaystorm_StormGeodeNative_loadedRapierPath<
    'local,
>(env: JNIEnv<'local>, _class: JClass<'local>) -> jstring {
    loaded_rapier_path()
        .and_then(|path| env.new_string(path).ok())
        .map_or(null_mut(), JString::into_raw)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_iridium126_createmanaindustry_content_allaystorm_StormGeodeNative_setIgnoringStaticTerrain<
    'local,
>(_env: JNIEnv<'local>, _class: JClass<'local>, handle: jlong, id: jint, ignore: jboolean) -> jboolean {
    if handle == 0 || !(handle as usize).is_multiple_of(align_of::<PhysicsScene>()) {
        return 0;
    }
    // Java calls only after matching the loaded official image to the tested build,
    // on the owning server thread with a fresh handle. Sable retains ownership.
    let scene = unsafe { &*(handle as *const PhysicsScene) };
    switch_terrain_collision(scene, id as LevelColliderID, ignore != 0) as jboolean
}

fn switch_terrain_collision(scene: &PhysicsScene, id: LevelColliderID, ignore: bool) -> bool {
    let (target_handle, body_handle) = {
        let Ok(sable) = scene.sable_data.read() else {
            return false;
        };
        let (Some(info), Some(&body)) = (sable.level_colliders.get(&id), sable.rigid_bodies.get(&id))
        else {
            return !ignore;
        };
        (info.collider, body)
    };
    let Ok(mut sim) = scene.sim_data.write() else {
        return false;
    };
    let Some(target) = sim.collider_set.get(target_handle) else {
        return !ignore;
    };
    let current = target.collision_groups();
    let desired = if ignore { IGNORE_STATIC_TERRAIN_GROUP } else { LEVEL_GROUP };
    if ignore {
        if (current != LEVEL_GROUP && current != IGNORE_STATIC_TERRAIN_GROUP)
            || target.parent() != Some(body_handle)
            || target.shape().shape_type() != ShapeType::Custom
            || !sim.rigid_body_set.get(body_handle).is_some_and(|body| body.is_dynamic())
        {
            return false;
        }
        // Sable inserts the standalone terrain collider in slot zero of the empty set.
        // Verify that identity and uniqueness before first modifying this scene.
        let Some((terrain, terrain_handle)) = sim.collider_set.get_unknown_gen(0) else {
            return false;
        };
        if terrain.parent().is_some() || terrain.shape().shape_type() != ShapeType::Custom {
            return false;
        }
        match terrain.collision_groups() {
            STATIC_TERRAIN_GROUP => {}
            LEVEL_GROUP => {
                if sim.collider_set.iter().any(|(handle, collider)| {
                    handle != terrain_handle && collider.parent().is_none()
                        && collider.shape().shape_type() == ShapeType::Custom
                }) {
                    return false;
                }
                sim.collider_set.get_mut(terrain_handle).unwrap()
                    .set_collision_groups(STATIC_TERRAIN_GROUP);
            }
            _ => return false,
        }
    } else if current != IGNORE_STATIC_TERRAIN_GROUP {
        return true;
    }

    if current != desired {
        sim.collider_set.get_mut(target_handle).unwrap().set_collision_groups(desired);
        if let Some(body) = sim.rigid_body_set.get_mut(body_handle) {
            body.wake_up(true);
        }
    }
    true
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::groups::ROPE_GROUP;

    #[test]
    fn only_the_lifting_sublevel_and_static_terrain_pairs_change() {
        let before = [
            LEVEL_GROUP, LEVEL_GROUP, LEVEL_GROUP, LEVEL_GROUP, ROPE_GROUP, InteractionGroups::all(),
        ];
        let after = [
            STATIC_TERRAIN_GROUP, IGNORE_STATIC_TERRAIN_GROUP, IGNORE_STATIC_TERRAIN_GROUP,
            LEVEL_GROUP, ROPE_GROUP, InteractionGroups::all(),
        ];
        for (a, &left) in after.iter().enumerate() {
            for (b, &right) in after.iter().enumerate() {
                let excluded = (a == 0 && (1..=2).contains(&b)) || (b == 0 && (1..=2).contains(&a));
                assert_eq!(left.test(right), before[a].test(before[b]) && !excluded, "{a} vs {b}");
            }
        }
    }
}
