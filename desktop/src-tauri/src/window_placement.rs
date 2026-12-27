use tauri::{Monitor, PhysicalPosition, PhysicalSize, WebviewWindow};

use crate::state::WindowGeometry;

pub const DEFAULT_LOGICAL_WIDTH: u32 = 1180;
pub const DEFAULT_LOGICAL_HEIGHT: u32 = 780;
pub const MIN_LOGICAL_WIDTH: u32 = 860;
pub const MIN_LOGICAL_HEIGHT: u32 = 620;

const FIRST_LAUNCH_MARGIN_LOGICAL_X: f64 = 24.0;
const FIRST_LAUNCH_MARGIN_LOGICAL_Y: f64 = 16.0;
const UNMAPPED_FALLBACK_FRAME_LOGICAL_H: f64 = 36.0;
const MINIMIZED_COORD_SENTINEL: i32 = -10_000;

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct MonitorWorkArea {
    pub x: i32,
    pub y: i32,
    pub width: u32,
    pub height: u32,
    pub scale_factor: f64,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct ComputedWindowPlacement {
    pub inner_width: u32,
    pub inner_height: u32,
    pub min_inner_width: u32,
    pub min_inner_height: u32,
    pub outer_x: i32,
    pub outer_y: i32,
    pub maximized: bool,
}

fn sanitize_scale(scale: f64) -> f64 {
    if scale.is_finite() && scale > 0.25 {
        scale
    } else {
        1.0
    }
}

fn rect_intersection_area(
    ax: i32,
    ay: i32,
    aw: u32,
    ah: u32,
    bx: i32,
    by: i32,
    bw: u32,
    bh: u32,
) -> u64 {
    let a_right = (ax as i64) + (aw as i64);
    let a_bottom = (ay as i64) + (ah as i64);
    let b_right = (bx as i64) + (bw as i64);
    let b_bottom = (by as i64) + (bh as i64);

    let left = (ax as i64).max(bx as i64);
    let top = (ay as i64).max(by as i64);
    let right = a_right.min(b_right);
    let bottom = a_bottom.min(b_bottom);

    if right <= left || bottom <= top {
        0
    } else {
        ((right - left) as u64).saturating_mul((bottom - top) as u64)
    }
}

fn rect_distance_sq_to_monitor(cx: i64, cy: i64, m: &MonitorWorkArea) -> u128 {
    let left = m.x as i64;
    let top = m.y as i64;
    let right = left + (m.width as i64);
    let bottom = top + (m.height as i64);

    let clamped_x = cx.clamp(left, right);
    let clamped_y = cy.clamp(top, bottom);
    let dx = (cx - clamped_x).unsigned_abs() as u128;
    let dy = (cy - clamped_y).unsigned_abs() as u128;
    dx * dx + dy * dy
}

fn select_target_monitor_for_saved(
    lx: i32,
    ly: i32,
    logical_w: u32,
    logical_h: u32,
    frame_w: u32,
    frame_h: u32,
    monitors: &[MonitorWorkArea],
    fallback: MonitorWorkArea,
) -> MonitorWorkArea {
    if monitors.is_empty() {
        return fallback;
    }

    let mut best_overlap = 0u64;
    let mut best_monitor = None;

    for m in monitors {
        let scale = sanitize_scale(m.scale_factor);
        let px = (lx as f64 * scale).round() as i32;
        let py = (ly as f64 * scale).round() as i32;
        let pw = ((logical_w as f64 * scale).round() as u32).saturating_add(frame_w);
        let ph = ((logical_h as f64 * scale).round() as u32).saturating_add(frame_h);
        let overlap = rect_intersection_area(px, py, pw, ph, m.x, m.y, m.width, m.height);
        if overlap > best_overlap {
            best_overlap = overlap;
            best_monitor = Some(*m);
        }
    }

    if let Some(found) = best_monitor {
        return found;
    }

    let fb_scale = sanitize_scale(fallback.scale_factor);
    let px = (lx as f64 * fb_scale).round() as i64;
    let py = (ly as f64 * fb_scale).round() as i64;
    let pw = ((logical_w as f64 * fb_scale).round() as i64) + (frame_w as i64);
    let ph = ((logical_h as f64 * fb_scale).round() as i64) + (frame_h as i64);
    let cx = px + pw / 2;
    let cy = py + ph / 2;

    monitors
        .iter()
        .copied()
        .min_by_key(|m| rect_distance_sq_to_monitor(cx, cy, m))
        .unwrap_or(fallback)
}

pub fn compute_window_placement(
    saved: Option<&WindowGeometry>,
    measured_frame_w: u32,
    measured_frame_h: u32,
    monitors: &[MonitorWorkArea],
    fallback: MonitorWorkArea,
) -> ComputedWindowPlacement {
    let valid_position = saved.and_then(|g| match (g.x, g.y) {
        (Some(x), Some(y)) if x > MINIMIZED_COORD_SENTINEL && y > MINIMIZED_COORD_SENTINEL => {
            Some((x, y))
        }
        _ => None,
    });

    let desired_logical_w = saved
        .map(|g| g.width.max(MIN_LOGICAL_WIDTH))
        .unwrap_or(DEFAULT_LOGICAL_WIDTH);
    let desired_logical_h = saved
        .map(|g| g.height.max(MIN_LOGICAL_HEIGHT))
        .unwrap_or(DEFAULT_LOGICAL_HEIGHT);

    let target = match valid_position {
        Some((lx, ly)) => select_target_monitor_for_saved(
            lx,
            ly,
            desired_logical_w,
            desired_logical_h,
            measured_frame_w,
            measured_frame_h,
            monitors,
            fallback,
        ),
        None => fallback,
    };

    let scale = sanitize_scale(target.scale_factor);
    let effective_frame_h = if measured_frame_w == 0 && measured_frame_h == 0 {
        (UNMAPPED_FALLBACK_FRAME_LOGICAL_H * scale).round() as u32
    } else {
        measured_frame_h
    };
    let effective_frame_w = measured_frame_w;

    let max_inner_w = target.width.saturating_sub(effective_frame_w).max(320);
    let max_inner_h = target.height.saturating_sub(effective_frame_h).max(240);

    let default_min_inner_w = (MIN_LOGICAL_WIDTH as f64 * scale).round() as u32;
    let default_min_inner_h = (MIN_LOGICAL_HEIGHT as f64 * scale).round() as u32;
    let min_inner_width = default_min_inner_w.min(max_inner_w);
    let min_inner_height = default_min_inner_h.min(max_inner_h);

    let (cap_inner_w, cap_inner_h) = if saved.is_none() {
        let margin_x = (FIRST_LAUNCH_MARGIN_LOGICAL_X * scale).round() as u32;
        let margin_y = (FIRST_LAUNCH_MARGIN_LOGICAL_Y * scale).round() as u32;
        (
            max_inner_w.saturating_sub(margin_x).max(min_inner_width),
            max_inner_h.saturating_sub(margin_y).max(min_inner_height),
        )
    } else {
        (max_inner_w, max_inner_h)
    };

    let desired_inner_w = (desired_logical_w as f64 * scale).round() as u32;
    let desired_inner_h = (desired_logical_h as f64 * scale).round() as u32;

    let inner_width = desired_inner_w.clamp(min_inner_width, cap_inner_w);
    let inner_height = desired_inner_h.clamp(min_inner_height, cap_inner_h);

    let outer_w = inner_width
        .saturating_add(effective_frame_w)
        .min(target.width);
    let outer_h = inner_height
        .saturating_add(effective_frame_h)
        .min(target.height);

    let max_x = target.x + (target.width.saturating_sub(outer_w) as i32);
    let max_y = target.y + (target.height.saturating_sub(outer_h) as i32);

    let (outer_x, outer_y) = match valid_position {
        Some((lx, ly)) => {
            let raw_x = (lx as f64 * scale).round() as i32;
            let raw_y = (ly as f64 * scale).round() as i32;
            (raw_x.clamp(target.x, max_x), raw_y.clamp(target.y, max_y))
        }
        None => (
            target.x + (target.width.saturating_sub(outer_w) as i32) / 2,
            target.y + (target.height.saturating_sub(outer_h) as i32) / 2,
        ),
    };

    ComputedWindowPlacement {
        inner_width,
        inner_height,
        min_inner_width,
        min_inner_height,
        outer_x,
        outer_y,
        maximized: saved.is_some_and(|g| g.maximized),
    }
}

pub fn clamp_physical_rect_to_monitors(
    outer_x: i32,
    outer_y: i32,
    inner_w: u32,
    inner_h: u32,
    frame_w: u32,
    frame_h: u32,
    monitors: &[MonitorWorkArea],
    fallback: MonitorWorkArea,
) -> Option<ComputedWindowPlacement> {
    if outer_x <= MINIMIZED_COORD_SENTINEL || outer_y <= MINIMIZED_COORD_SENTINEL {
        return None;
    }

    let outer_w = inner_w.saturating_add(frame_w);
    let outer_h = inner_h.saturating_add(frame_h);

    let mut best_overlap = 0u64;
    let mut target = None;
    for m in monitors {
        let overlap = rect_intersection_area(
            outer_x, outer_y, outer_w, outer_h, m.x, m.y, m.width, m.height,
        );
        if overlap > best_overlap {
            best_overlap = overlap;
            target = Some(*m);
        }
    }

    let chosen = target.unwrap_or_else(|| {
        let cx = (outer_x as i64) + (outer_w as i64) / 2;
        let cy = (outer_y as i64) + (outer_h as i64) / 2;
        monitors
            .iter()
            .copied()
            .min_by_key(|m| rect_distance_sq_to_monitor(cx, cy, m))
            .unwrap_or(fallback)
    });

    let scale = sanitize_scale(chosen.scale_factor);
    let max_inner_w = chosen.width.saturating_sub(frame_w).max(320);
    let max_inner_h = chosen.height.saturating_sub(frame_h).max(240);
    let min_inner_width = ((MIN_LOGICAL_WIDTH as f64 * scale).round() as u32).min(max_inner_w);
    let min_inner_height = ((MIN_LOGICAL_HEIGHT as f64 * scale).round() as u32).min(max_inner_h);

    let new_inner_w = inner_w.clamp(min_inner_width, max_inner_w);
    let new_inner_h = inner_h.clamp(min_inner_height, max_inner_h);
    let new_outer_w = new_inner_w.saturating_add(frame_w).min(chosen.width);
    let new_outer_h = new_inner_h.saturating_add(frame_h).min(chosen.height);

    let max_x = chosen.x + (chosen.width.saturating_sub(new_outer_w) as i32);
    let max_y = chosen.y + (chosen.height.saturating_sub(new_outer_h) as i32);
    let new_x = outer_x.clamp(chosen.x, max_x);
    let new_y = outer_y.clamp(chosen.y, max_y);

    if new_inner_w == inner_w && new_inner_h == inner_h && new_x == outer_x && new_y == outer_y {
        return None;
    }

    Some(ComputedWindowPlacement {
        inner_width: new_inner_w,
        inner_height: new_inner_h,
        min_inner_width,
        min_inner_height,
        outer_x: new_x,
        outer_y: new_y,
        maximized: false,
    })
}

fn monitor_to_work_area(m: &Monitor) -> Option<MonitorWorkArea> {
    let wa = m.work_area();
    let (x, y, width, height) = if wa.size.width > 0 && wa.size.height > 0 {
        (wa.position.x, wa.position.y, wa.size.width, wa.size.height)
    } else {
        let pos = m.position();
        let sz = m.size();
        if sz.width == 0 || sz.height == 0 {
            return None;
        }
        (pos.x, pos.y, sz.width, sz.height)
    };
    Some(MonitorWorkArea {
        x,
        y,
        width,
        height,
        scale_factor: sanitize_scale(m.scale_factor()),
    })
}

fn collect_window_monitors(
    window: &WebviewWindow,
) -> Option<(Vec<MonitorWorkArea>, MonitorWorkArea)> {
    let monitors: Vec<MonitorWorkArea> = window
        .available_monitors()
        .ok()
        .into_iter()
        .flatten()
        .filter_map(|m| monitor_to_work_area(&m))
        .collect();

    let fallback = window
        .current_monitor()
        .ok()
        .flatten()
        .and_then(|m| monitor_to_work_area(&m))
        .or_else(|| {
            window
                .primary_monitor()
                .ok()
                .flatten()
                .and_then(|m| monitor_to_work_area(&m))
        })
        .or_else(|| monitors.first().copied())?;

    let list = if monitors.is_empty() {
        vec![fallback]
    } else {
        monitors
    };
    Some((list, fallback))
}

fn measure_frame_delta(window: &WebviewWindow) -> (u32, u32) {
    match (window.outer_size(), window.inner_size()) {
        (Ok(outer), Ok(inner)) => (
            outer.width.saturating_sub(inner.width),
            outer.height.saturating_sub(inner.height),
        ),
        _ => (0, 0),
    }
}

fn apply_computed_placement(window: &WebviewWindow, placement: ComputedWindowPlacement) {
    let _ = window.set_min_size(Some(PhysicalSize::new(
        placement.min_inner_width,
        placement.min_inner_height,
    )));
    let _ = window.set_position(PhysicalPosition::new(placement.outer_x, placement.outer_y));
    let _ = window.set_size(PhysicalSize::new(
        placement.inner_width,
        placement.inner_height,
    ));
    let _ = window.set_position(PhysicalPosition::new(placement.outer_x, placement.outer_y));
    if placement.maximized {
        let _ = window.maximize();
    }
}

pub fn apply_initial_window_placement(window: &WebviewWindow, saved: Option<&WindowGeometry>) {
    let Some((monitors, fallback)) = collect_window_monitors(window) else {
        if saved.is_none() {
            let _ = window.center();
        }
        return;
    };
    let (frame_w, frame_h) = measure_frame_delta(window);
    let placement = compute_window_placement(saved, frame_w, frame_h, &monitors, fallback);
    apply_computed_placement(window, placement);
}

pub fn clamp_existing_window_to_work_area(window: &WebviewWindow) {
    if window.is_maximized().unwrap_or(false) || window.is_minimized().unwrap_or(false) {
        return;
    }
    let (Ok(pos), Ok(inner)) = (window.outer_position(), window.inner_size()) else {
        return;
    };
    let Some((monitors, fallback)) = collect_window_monitors(window) else {
        return;
    };
    let (frame_w, frame_h) = measure_frame_delta(window);
    if let Some(adjusted) = clamp_physical_rect_to_monitors(
        pos.x,
        pos.y,
        inner.width,
        inner.height,
        frame_w,
        frame_h,
        &monitors,
        fallback,
    ) {
        apply_computed_placement(window, adjusted);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn clamps_and_centers_default_window_above_taskbar_on_1280x800() {
        let monitor = MonitorWorkArea {
            x: 0,
            y: 0,
            width: 1280,
            height: 752,
            scale_factor: 1.0,
        };
        let p = compute_window_placement(None, 16, 39, &[monitor], monitor);
        let outer_w = p.inner_width + 16;
        let outer_h = p.inner_height + 39;

        assert_eq!(p.inner_width, 1180);
        assert!(p.inner_height < 780);
        assert!(p.inner_height >= 620);
        assert!(p.outer_x >= 0);
        assert!(p.outer_y >= 0);
        assert!(p.outer_x + (outer_w as i32) <= 1280);
        assert!(
            p.outer_y + (outer_h as i32) <= 752,
            "bottom edge {} must stay above taskbar work_area 752",
            p.outer_y + (outer_h as i32)
        );
        // Centered horizontally and vertically within work_area
        assert_eq!(p.outer_x, (1280 - outer_w as i32) / 2);
        assert_eq!(p.outer_y, (752 - outer_h as i32) / 2);
    }

    #[test]
    fn keeps_default_1180x780_on_1080p_and_handles_high_dpi_small_screens() {
        let fhd = MonitorWorkArea {
            x: 0,
            y: 0,
            width: 1920,
            height: 1032,
            scale_factor: 1.0,
        };
        let p_fhd = compute_window_placement(None, 16, 39, &[fhd], fhd);
        assert_eq!(p_fhd.inner_width, 1180);
        assert_eq!(p_fhd.inner_height, 780);
        assert_eq!(p_fhd.outer_x, (1920 - (1180 + 16)) / 2);
        assert_eq!(p_fhd.outer_y, (1032 - (780 + 39)) / 2);

        // 1280x800 at 125% DPI where physical work_area height (740) < 620 * 1.25 + 48
        let hidpi_compact = MonitorWorkArea {
            x: 0,
            y: 0,
            width: 1280,
            height: 740,
            scale_factor: 1.25,
        };
        let p_compact = compute_window_placement(None, 20, 48, &[hidpi_compact], hidpi_compact);
        assert!(p_compact.min_inner_height <= p_compact.inner_height);
        assert!(p_compact.outer_y >= 0);
        assert!(p_compact.outer_y + ((p_compact.inner_height + 48) as i32) <= 740);
    }

    #[test]
    fn pulls_offscreen_and_oversized_saved_geometry_back_into_work_area() {
        let primary = MonitorWorkArea {
            x: 0,
            y: 0,
            width: 1280,
            height: 752,
            scale_factor: 1.0,
        };

        // Unplugged right-hand external monitor (x = 2200, y = 120) and taller than work_area
        let offscreen_right = WindowGeometry {
            width: 1180,
            height: 780,
            x: Some(2200),
            y: Some(120),
            maximized: false,
        };
        let p1 = compute_window_placement(Some(&offscreen_right), 16, 39, &[primary], primary);
        assert!(p1.outer_x >= 0);
        assert!(p1.outer_y >= 0);
        assert!(p1.outer_x + ((p1.inner_width + 16) as i32) <= 1280);
        assert!(p1.outer_y + ((p1.inner_height + 39) as i32) <= 752);

        // Negative titlebar coordinates off top-left edge
        let offscreen_top_left = WindowGeometry {
            width: 960,
            height: 640,
            x: Some(-500),
            y: Some(-120),
            maximized: false,
        };
        let p2 = compute_window_placement(Some(&offscreen_top_left), 16, 39, &[primary], primary);
        assert_eq!(p2.outer_x, 0);
        assert_eq!(p2.outer_y, 0);
        assert_eq!(p2.inner_width, 960);
        assert_eq!(p2.inner_height, 640);

        // Legacy minimized coordinates (-32000, -32000) re-center inside work_area
        let minimized_saved = WindowGeometry {
            width: 1000,
            height: 680,
            x: Some(-32000),
            y: Some(-32000),
            maximized: false,
        };
        let p3 = compute_window_placement(Some(&minimized_saved), 16, 39, &[primary], primary);
        assert_eq!(p3.outer_x, (1280 - (1000 + 16)) / 2);
        assert_eq!(p3.outer_y, (752 - (680 + 39)) / 2);

        // Valid secondary monitor position stays on secondary monitor
        let secondary = MonitorWorkArea {
            x: 1280,
            y: 0,
            width: 1920,
            height: 1032,
            scale_factor: 1.0,
        };
        let on_secondary = WindowGeometry {
            width: 1100,
            height: 760,
            x: Some(1500),
            y: Some(80),
            maximized: false,
        };
        let p4 =
            compute_window_placement(Some(&on_secondary), 16, 39, &[primary, secondary], primary);
        assert_eq!(p4.outer_x, 1500);
        assert_eq!(p4.outer_y, 80);
        assert_eq!(p4.inner_width, 1100);
        assert_eq!(p4.inner_height, 760);
    }

    #[test]
    fn clamp_physical_rect_handles_sentinel_inbounds_overlap_and_nearest_monitor() {
        let left = MonitorWorkArea {
            x: 0,
            y: 0,
            width: 1920,
            height: 1040,
            scale_factor: 1.0,
        };
        let right = MonitorWorkArea {
            x: 1920,
            y: 0,
            width: 1920,
            height: 1040,
            scale_factor: f64::NAN, // exercises sanitize_scale fallback to 1.0
        };
        let monitors = [left, right];

        // Minimized sentinel returns None
        assert!(
            clamp_physical_rect_to_monitors(-32000, -32000, 1180, 780, 0, 30, &monitors, left)
                .is_none()
        );

        // Already valid inside left monitor returns None (no-op)
        assert!(
            clamp_physical_rect_to_monitors(100, 80, 1180, 780, 0, 30, &monitors, left).is_none()
        );

        // Straddling border mostly on right monitor -> clamps onto right monitor
        let straddle =
            clamp_physical_rect_to_monitors(1700, -40, 1000, 700, 0, 30, &monitors, left)
                .expect("should clamp onto right monitor");
        assert_eq!(straddle.outer_x, 1920);
        assert_eq!(straddle.outer_y, 0);

        // Completely detached far to the right -> nearest monitor by squared distance is `right`
        let detached =
            clamp_physical_rect_to_monitors(5000, 200, 1000, 700, 0, 30, &monitors, left)
                .expect("should pull back to nearest monitor");
        assert_eq!(detached.outer_x, 1920 + 1920 - 1000);
        assert_eq!(detached.outer_y, 200);
    }
}
