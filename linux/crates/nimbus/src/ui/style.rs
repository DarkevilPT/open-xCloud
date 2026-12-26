use crate::settings::Theme;
use egui::{Color32, Stroke};

pub const ACCENT: Color32 = Color32::from_rgb(91, 205, 42);
pub const ACCENT_BRIGHT: Color32 = Color32::from_rgb(123, 227, 58);
pub const BG: Color32 = Color32::from_rgb(7, 11, 20);
pub const BG_SHELL: Color32 = Color32::from_rgba_unmultiplied_const(8, 13, 27, 244);
pub const BG_CARD: Color32 = Color32::from_rgb(17, 26, 43);
pub const BG_CARD_HOVER: Color32 = Color32::from_rgb(27, 41, 61);
pub const TEXT_DIM: Color32 = Color32::from_rgb(147, 161, 182);

pub fn apply(ctx: &egui::Context, theme: Theme) {
    ctx.all_styles_mut(|style| {
        use egui::{FontFamily, FontId, TextStyle};
        style.text_styles = [
            (
                TextStyle::Heading,
                FontId::new(30.0, FontFamily::Proportional),
            ),
            (TextStyle::Body, FontId::new(17.0, FontFamily::Proportional)),
            (
                TextStyle::Button,
                FontId::new(17.0, FontFamily::Proportional),
            ),
            (
                TextStyle::Small,
                FontId::new(13.0, FontFamily::Proportional),
            ),
            (
                TextStyle::Monospace,
                FontId::new(14.0, FontFamily::Monospace),
            ),
        ]
        .into();
        style.spacing.item_spacing = egui::vec2(10.0, 10.0);
        style.spacing.button_padding = egui::vec2(16.0, 8.0);
        style.spacing.interact_size.y = 34.0;
        style.animation_time = 0.2;
        style.scroll_animation = egui::style::ScrollAnimation::default();

        let v = &mut style.visuals;
        *v = egui::Visuals::dark();
        let (panel, window, extreme, inactive, hover, active) = match theme {
            Theme::Classic => (
                BG,
                Color32::from_rgb(11, 17, 32),
                Color32::from_rgb(9, 14, 26),
                Color32::from_rgb(20, 32, 55),
                Color32::from_rgb(35, 54, 39),
                ACCENT,
            ),
            Theme::Glass => (
                Color32::from_rgb(5, 8, 16),
                Color32::from_rgb(13, 22, 37),
                Color32::from_rgb(4, 7, 13),
                Color32::from_rgb(22, 36, 58),
                Color32::from_rgb(37, 67, 51),
                Color32::from_rgb(106, 210, 61),
            ),
            Theme::MaterialYou => (
                Color32::from_rgb(18, 16, 23),
                Color32::from_rgb(35, 31, 41),
                Color32::from_rgb(18, 16, 23),
                Color32::from_rgb(50, 44, 60),
                Color32::from_rgb(73, 60, 88),
                Color32::from_rgb(208, 188, 255),
            ),
        };
        v.panel_fill = panel;
        v.window_fill = window;
        v.extreme_bg_color = extreme;
        v.selection.bg_fill = ACCENT;
        v.selection.stroke = Stroke::new(2.0, Color32::WHITE);
        v.hyperlink_color = ACCENT_BRIGHT;
        v.weak_text_color = Some(TEXT_DIM);
        v.disabled_alpha = 0.65;

        let w = &mut v.widgets;
        w.noninteractive.fg_stroke = Stroke::new(1.0, Color32::from_gray(220));
        w.inactive.weak_bg_fill = inactive;
        w.inactive.bg_fill = inactive;
        w.inactive.bg_stroke = Stroke::new(1.0, Color32::from_rgb(38, 52, 76));
        w.inactive.fg_stroke = Stroke::new(1.0, Color32::from_gray(225));
        w.hovered.weak_bg_fill = hover;
        w.hovered.bg_fill = hover;
        w.hovered.bg_stroke = Stroke::new(2.0, ACCENT_BRIGHT);
        w.active.weak_bg_fill = active;
        w.active.bg_fill = active;
        w.active.bg_stroke = Stroke::new(3.0, Color32::WHITE);
        w.active.fg_stroke = Stroke::new(1.5, Color32::WHITE);
    });
}

pub fn set_reduce_motion(ctx: &egui::Context, reduce: bool) {
    ctx.all_styles_mut(|style| {
        style.animation_time = if reduce { 0.0 } else { 0.2 };
        style.scroll_animation = if reduce {
            egui::style::ScrollAnimation::none()
        } else {
            egui::style::ScrollAnimation::default()
        };
    });
}

pub fn paint_focus_ring(painter: &egui::Painter, rect: egui::Rect, radius: f32) {
    painter.rect_stroke(
        rect.expand(3.0),
        radius + 3.0,
        Stroke::new(6.0, Color32::from_black_alpha(190)),
        egui::StrokeKind::Outside,
    );
    painter.rect_stroke(
        rect.expand(5.0),
        radius + 5.0,
        Stroke::new(3.0, ACCENT_BRIGHT),
        egui::StrokeKind::Outside,
    );
}
