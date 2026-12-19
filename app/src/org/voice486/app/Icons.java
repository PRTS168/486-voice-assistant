package org.voice486.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

/**
 * 单色线性矢量图标集（24×24 网格，1.7px 描边，圆头圆角），全部用 Canvas 直接绘制。
 * v0.4：重绘齿轮（更接近真实齿形）、细化信息层级图标，新增审核天平 / 工具箱 / 审核模型 / 盾牌对勾 / 日月。
 */
public final class Icons {
    private Icons() {}

    public static final int MENU = 1, SETTINGS = 2, HISTORY = 3, MIC = 4, SEND = 5, BACK = 6, CHEVRON = 7,
            CLOSE = 8, CHECK = 9, PLUS = 10, CHAT = 11, TERMINAL = 12, SHIELD = 13, CPU = 14, USER = 15,
            KEY = 16, DATABASE = 17, SLIDERS = 18, INFO = 19, STOP = 20, TRASH = 21, REFRESH = 22,
            SPARK = 23, WAVE = 24, POWER = 25, EXPORT = 26,
            SHIELD_CHECK = 27, SCALE = 28, TOOLBOX = 29, ROBOT = 30, SUN = 31, MOON = 32;

    public static View view(Context c, int kind, float sizeDp, int color) {
        IconView v = new IconView(c, kind, color);
        v.setLayoutParams(new android.view.ViewGroup.LayoutParams(Theme.dpi(c, Math.round(sizeDp)), Theme.dpi(c, Math.round(sizeDp))));
        return v;
    }

    public static class IconView extends View {
        private int kind;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        public IconView(Context c, int kind, int color) {
            super(c);
            this.kind = kind;
            p.setColor(color);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
        }

        public void setColor(int color) {
            p.setColor(color);
            invalidate();
        }

        public void setIcon(int kind) {
            if (this.kind != kind) {
                this.kind = kind;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas cv) {
            float w = getWidth(), h = getHeight();
            float s = Math.min(w, h) / 24f;
            p.setStyle(Paint.Style.STROKE);
            cv.save();
            cv.translate((w - 24 * s) / 2f, (h - 24 * s) / 2f);
            cv.scale(s, s);
            // 画布已缩放：描边宽度按 24 网格单位设置（只缩放一次，线宽才对）
            p.setStrokeWidth(1.7f);
            drawIcon(cv);
            cv.restore();
        }

        private void line(Canvas cv, float x1, float y1, float x2, float y2) {
            cv.drawLine(x1, y1, x2, y2, p);
        }
        private void poly(Canvas cv, float... xy) {
            path.reset();
            path.moveTo(xy[0], xy[1]);
            for (int i = 2; i + 1 < xy.length; i += 2) path.lineTo(xy[i], xy[i + 1]);
            cv.drawPath(path, p);
        }
        private void polyClosed(Canvas cv, float... xy) {
            path.reset();
            path.moveTo(xy[0], xy[1]);
            for (int i = 2; i + 1 < xy.length; i += 2) path.lineTo(xy[i], xy[i + 1]);
            path.close();
            cv.drawPath(path, p);
        }
        private void rect(Canvas cv, float l, float t, float r, float b, float rad) {
            cv.drawRoundRect(l, t, r, b, rad, rad, p);
        }
        private void circle(Canvas cv, float cx, float cy, float r) {
            cv.drawCircle(cx, cy, r, p);
        }
        private void dot(Canvas cv, float cx, float cy, float r) {
            Paint.Style old = p.getStyle();
            p.setStyle(Paint.Style.FILL);
            cv.drawCircle(cx, cy, r, p);
            p.setStyle(old);
        }
        private void shieldPath(Canvas cv) {
            path.reset();
            path.moveTo(12, 2.8f);
            path.lineTo(19.2f, 5.7f);
            path.lineTo(19.2f, 11.3f);
            path.quadTo(19.2f, 17.4f, 12, 21.2f);
            path.quadTo(4.8f, 17.4f, 4.8f, 11.3f);
            path.lineTo(4.8f, 5.7f);
            path.close();
            cv.drawPath(path, p);
        }

        private void drawIcon(Canvas cv) {
            switch (kind) {
                case MENU:
                    line(cv, 4, 7, 20, 7); line(cv, 4, 12, 20, 12); line(cv, 4, 17, 20, 17);
                    break;
                case SETTINGS: {
                    // 经典八齿齿轮：齿廓多边形 + 内孔（比“花形”更易识别为设置）
                    int teeth = 8;
                    float rOut = 9.3f, rIn = 7.0f, rHole = 2.9f;
                    double step = Math.PI * 2 / teeth;
                    double base = -Math.PI / 2;
                    path.reset();
                    boolean first = true;
                    for (int i = 0; i < teeth; i++) {
                        double a = base + step * i;
                        double[] angs = {a - step * 0.29, a - step * 0.17, a + step * 0.17, a + step * 0.29};
                        float[] rs = {rIn, rOut, rOut, rIn};
                        for (int k = 0; k < 4; k++) {
                            float x = 12 + (float) Math.cos(angs[k]) * rs[k];
                            float y = 12 + (float) Math.sin(angs[k]) * rs[k];
                            if (first) { path.moveTo(x, y); first = false; } else path.lineTo(x, y);
                        }
                    }
                    path.close();
                    Paint.Join oldJoin = p.getStrokeJoin();
                    p.setStrokeJoin(Paint.Join.ROUND);
                    cv.drawPath(path, p);
                    p.setStrokeJoin(oldJoin);
                    circle(cv, 12, 12, rHole);
                    break;
                }
                case HISTORY:
                    circle(cv, 12, 12, 8.2f);
                    poly(cv, 12, 7.2f, 12, 12, 15.6f, 14.2f);
                    break;
                case MIC:
                    rect(cv, 9.1f, 2.8f, 14.9f, 13.6f, 2.9f);
                    cv.drawArc(6.2f, 6.2f, 17.8f, 17.0f, 0, 180, false, p);
                    line(cv, 12, 17.0f, 12, 21);
                    line(cv, 8.4f, 21, 15.6f, 21);
                    break;
                case SEND:
                    line(cv, 12, 19.5f, 12, 5);
                    poly(cv, 6.4f, 10.6f, 12, 5, 17.6f, 10.6f);
                    break;
                case BACK:
                    poly(cv, 14.5f, 5.5f, 8, 12, 14.5f, 18.5f);
                    break;
                case CHEVRON:
                    poly(cv, 9.5f, 5.5f, 16, 12, 9.5f, 18.5f);
                    break;
                case CLOSE:
                    line(cv, 6.5f, 6.5f, 17.5f, 17.5f);
                    line(cv, 17.5f, 6.5f, 6.5f, 17.5f);
                    break;
                case CHECK:
                    poly(cv, 5, 12.5f, 10, 17.5f, 19, 7.5f);
                    break;
                case PLUS:
                    line(cv, 12, 5, 12, 19); line(cv, 5, 12, 19, 12);
                    break;
                case CHAT:
                    rect(cv, 4, 5.2f, 20, 16.4f, 2.6f);
                    poly(cv, 8, 16.4f, 8, 20.8f, 12.8f, 16.4f);
                    line(cv, 8, 9.6f, 16, 9.6f);
                    line(cv, 8, 12.8f, 13.4f, 12.8f);
                    break;
                case TERMINAL:
                    rect(cv, 3, 5, 21, 19, 2.5f);
                    poly(cv, 7, 9.6f, 10.8f, 12.4f, 7, 15.2f);
                    line(cv, 12.8f, 15.2f, 17, 15.2f);
                    break;
                case SHIELD:
                    shieldPath(cv);
                    break;
                case SHIELD_CHECK:
                    shieldPath(cv);
                    poly(cv, 8.6f, 11.8f, 11.1f, 14.3f, 15.4f, 9.6f);
                    break;
                case SCALE:
                    // 审核天平：立柱 + 横梁 + 两只秤盘
                    line(cv, 12, 4.8f, 12, 20.4f);
                    line(cv, 8, 20.4f, 16, 20.4f);
                    line(cv, 4.6f, 7.0f, 19.4f, 7.0f);
                    circle(cv, 12, 4.8f, 1.35f);
                    line(cv, 4.6f, 7.0f, 2.4f, 12.8f);
                    line(cv, 4.6f, 7.0f, 6.8f, 12.8f);
                    cv.drawArc(2.4f, 9.6f, 6.8f, 16.4f, 0, 180, false, p);
                    line(cv, 19.4f, 7.0f, 17.2f, 12.8f);
                    line(cv, 19.4f, 7.0f, 21.6f, 12.8f);
                    cv.drawArc(17.2f, 9.6f, 21.6f, 16.4f, 0, 180, false, p);
                    break;
                case TOOLBOX:
                    rect(cv, 3, 8.2f, 21, 20, 2.2f);
                    poly(cv, 8.6f, 8.2f, 8.6f, 5.6f, 15.4f, 5.6f, 15.4f, 8.2f);
                    line(cv, 3, 13.0f, 21, 13.0f);
                    rect(cv, 10.2f, 11.4f, 13.8f, 14.6f, 0.8f);
                    break;
                case ROBOT:
                    rect(cv, 4.4f, 7.8f, 19.6f, 19.2f, 3.0f);
                    line(cv, 12, 7.8f, 12, 5.0f);
                    circle(cv, 12, 4.0f, 1.2f);
                    dot(cv, 9.0f, 12.8f, 1.25f);
                    dot(cv, 15.0f, 12.8f, 1.25f);
                    line(cv, 9.2f, 16.2f, 14.8f, 16.2f);
                    line(cv, 4.4f, 12.4f, 2.6f, 12.4f);
                    line(cv, 19.6f, 12.4f, 21.4f, 12.4f);
                    break;
                case SUN:
                    circle(cv, 12, 12, 3.9f);
                    for (int i = 0; i < 8; i++) {
                        double a = Math.PI * i / 4.0;
                        float c = (float) Math.cos(a), sn = (float) Math.sin(a);
                        line(cv, 12 + c * 6.5f, 12 + sn * 6.5f, 12 + c * 9.0f, 12 + sn * 9.0f);
                    }
                    break;
                case MOON:
                    path.reset();
                    path.moveTo(14.4f, 4.4f);
                    path.quadTo(8.4f, 6.0f, 8.2f, 12.0f);
                    path.quadTo(8.4f, 18.0f, 14.4f, 19.6f);
                    path.quadTo(11.2f, 16.0f, 11.4f, 12.0f);
                    path.quadTo(11.2f, 8.0f, 14.4f, 4.4f);
                    path.close();
                    cv.drawPath(path, p);
                    break;
                case CPU:
                    rect(cv, 6.4f, 6.4f, 17.6f, 17.6f, 2.0f);
                    rect(cv, 9.8f, 9.8f, 14.2f, 14.2f, 0.8f);
                    line(cv, 9.4f, 6.4f, 9.4f, 3.6f); line(cv, 14.6f, 6.4f, 14.6f, 3.6f);
                    line(cv, 9.4f, 17.6f, 9.4f, 20.4f); line(cv, 14.6f, 17.6f, 14.6f, 20.4f);
                    line(cv, 6.4f, 9.4f, 3.6f, 9.4f); line(cv, 6.4f, 14.6f, 3.6f, 14.6f);
                    line(cv, 17.6f, 9.4f, 20.4f, 9.4f); line(cv, 17.6f, 14.6f, 20.4f, 14.6f);
                    break;
                case USER:
                    circle(cv, 12, 8.2f, 3.5f);
                    path.reset();
                    path.moveTo(4.8f, 20.2f);
                    path.quadTo(5.4f, 13.8f, 12, 13.8f);
                    path.quadTo(18.6f, 13.8f, 19.2f, 20.2f);
                    cv.drawPath(path, p);
                    break;
                case KEY:
                    circle(cv, 7.6f, 12, 3.3f);
                    line(cv, 10.9f, 12, 20.6f, 12);
                    line(cv, 16.4f, 12, 16.4f, 15.2f);
                    line(cv, 19.6f, 12, 19.6f, 14.6f);
                    break;
                case DATABASE:
                    cv.drawOval(5, 4.6f, 19, 9.4f, p);
                    line(cv, 5, 7, 5, 17);
                    line(cv, 19, 7, 19, 17);
                    cv.drawArc(5, 9.4f, 19, 14.2f, 0, 180, false, p);
                    cv.drawArc(5, 14.6f, 19, 19.4f, 0, 180, false, p);
                    break;
                case SLIDERS:
                    line(cv, 4, 6.5f, 20, 6.5f);
                    line(cv, 4, 12, 20, 12);
                    line(cv, 4, 17.5f, 20, 17.5f);
                    dot(cv, 9, 6.5f, 2.2f);
                    dot(cv, 15, 12, 2.2f);
                    dot(cv, 7.5f, 17.5f, 2.2f);
                    break;
                case INFO:
                    circle(cv, 12, 12, 8.6f);
                    line(cv, 12, 11, 12, 16.6f);
                    dot(cv, 12, 7.8f, 1.1f);
                    break;
                case STOP:
                    p.setStyle(Paint.Style.FILL);
                    cv.drawRoundRect(6.5f, 6.5f, 17.5f, 17.5f, 2f, 2f, p);
                    p.setStyle(Paint.Style.STROKE);
                    break;
                case TRASH:
                    line(cv, 4, 7, 20, 7);
                    poly(cv, 9, 7, 9, 4, 15, 4, 15, 7);
                    poly(cv, 6.5f, 7, 7.5f, 20, 16.5f, 20, 17.5f, 7);
                    line(cv, 10.2f, 10.5f, 10.2f, 16.5f);
                    line(cv, 13.8f, 10.5f, 13.8f, 16.5f);
                    break;
                case REFRESH:
                    cv.drawArc(4.6f, 4.6f, 19.4f, 19.4f, -50, 290, false, p);
                    poly(cv, 15.2f, 2.6f, 18.8f, 6.2f, 14.2f, 8.4f);
                    break;
                case SPARK:
                    path.reset();
                    path.moveTo(12, 3);
                    path.quadTo(13.4f, 10.6f, 21, 12);
                    path.quadTo(13.4f, 13.4f, 12, 21);
                    path.quadTo(10.6f, 13.4f, 3, 12);
                    path.quadTo(10.6f, 10.6f, 12, 3);
                    path.close();
                    cv.drawPath(path, p);
                    break;
                case WAVE:
                    line(cv, 5, 10, 5, 14);
                    line(cv, 8.5f, 7, 8.5f, 17);
                    line(cv, 12, 4, 12, 20);
                    line(cv, 15.5f, 8, 15.5f, 16);
                    line(cv, 19, 10.5f, 19, 13.5f);
                    break;
                case POWER:
                    cv.drawArc(4.4f, 4.8f, 19.6f, 20, -58, 296, false, p);
                    line(cv, 12, 2.8f, 12, 11);
                    break;
                case EXPORT:
                    line(cv, 12, 4, 12, 15);
                    poly(cv, 8, 11, 12, 15, 16, 11);
                    poly(cv, 5, 15.5f, 5, 20, 19, 20, 19, 15.5f);
                    break;
                default:
                    circle(cv, 12, 12, 8);
                    break;
            }
        }
    }
}