use anyhow::{Context, Result, bail};
use objc2::{
    msg_send,
    rc::{Retained, autoreleasepool},
    runtime::{AnyClass, AnyObject},
};
use objc2_foundation::{NSBundle, NSString};

#[link(name = "ServiceManagement", kind = "framework")]
unsafe extern "C" {}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Status {
    Enabled,
    Disabled,
    RequiresApproval,
    Unavailable,
}

fn main_app_service() -> Option<Retained<AnyObject>> {
    // Runtime lookup keeps the app launchable on macOS versions before 13.
    let class = AnyClass::get(c"SMAppService")?;
    // Only a packaged application can register its main bundle as a login item.
    NSBundle::mainBundle().bundleIdentifier()?;
    // SAFETY: mainAppService returns a ServiceManagement-owned object.
    unsafe { msg_send![class, mainAppService] }
}

fn service_status(service: &AnyObject) -> Status {
    // SAFETY: SMAppService.status is an NSInteger-backed enum.
    let status: isize = unsafe { msg_send![service, status] };
    match status {
        // A packaged app can be NotFound until it registers for the first time.
        0 | 3 => Status::Disabled,
        1 => Status::Enabled,
        2 => Status::RequiresApproval,
        _ => Status::Unavailable,
    }
}

pub fn status() -> Status {
    autoreleasepool(|_| {
        main_app_service()
            .as_deref()
            .map_or(Status::Unavailable, service_status)
    })
}

pub fn set_enabled(enabled: bool) -> Result<Status> {
    autoreleasepool(|_| {
        let service = main_app_service()
            .context("Login items require an installed app on macOS 13 or later")?;
        let previous = service_status(&service);
        let desired = if enabled {
            Status::Enabled
        } else {
            Status::Disabled
        };
        if previous == desired || (enabled && previous == Status::RequiresApproval) {
            return Ok(previous);
        }
        if previous == Status::Unavailable {
            bail!("macOS could not find the application to register as a login item");
        }

        let mut error: Option<Retained<AnyObject>> = None;
        // SAFETY: Both SMAppService methods take an autoreleased NSError out
        // parameter and return a BOOL. objc2 retains the error for inspection.
        let changed: bool = unsafe {
            if enabled {
                msg_send![&*service, registerAndReturnError: &mut error]
            } else {
                msg_send![&*service, unregisterAndReturnError: &mut error]
            }
        };
        let current = service_status(&service);
        if changed || current == desired || (enabled && current == Status::RequiresApproval) {
            return Ok(current);
        }
        if let Some(error) = error {
            // SAFETY: The failure out parameter is an NSError.
            let description: Retained<NSString> =
                unsafe { msg_send![&*error, localizedDescription] };
            bail!("{description}");
        }
        bail!("macOS could not change the login item")
    })
}

pub fn open_login_items() -> Result<()> {
    let class = AnyClass::get(c"SMAppService").context("Login items require macOS 13 or later")?;
    // SAFETY: SMAppService exposes this class method to show System Settings.
    let _: () = unsafe { msg_send![class, openSystemSettingsLoginItems] };
    Ok(())
}
