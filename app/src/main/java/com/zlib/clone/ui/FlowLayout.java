package com.zlib.clone.ui;

import android.content.Context;
import android.util.AttributeSet;
import android.view.View;
import android.view.ViewGroup;

/**
 * 极简原生自动换行流式布局（纯 ViewGroup，零外部依赖）：
 * 用于书籍详情元数据胶囊流与书库最近搜索历史标签。
 */
public class FlowLayout extends ViewGroup {

    private int horizontalSpacing;
    private int verticalSpacing;

    public FlowLayout(Context context) {
        super(context);
        init(context);
    }

    public FlowLayout(Context context, AttributeSet attrs) {
        super(context, attrs);
        init(context);
    }

    public FlowLayout(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init(context);
    }

    private void init(Context context) {
        horizontalSpacing = Ui.dp(context, 8f);
        verticalSpacing = Ui.dp(context, 8f);
    }

    public void setSpacing(int horizontalPx, int verticalPx) {
        this.horizontalSpacing = Math.max(0, horizontalPx);
        this.verticalSpacing = Math.max(0, verticalPx);
        requestLayout();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int widthMode = MeasureSpec.getMode(widthMeasureSpec);
        int maxWidth = widthMode == MeasureSpec.UNSPECIFIED
                ? Integer.MAX_VALUE : MeasureSpec.getSize(widthMeasureSpec);
        int padLeft = getPaddingLeft();
        int padRight = getPaddingRight();
        int padTop = getPaddingTop();
        int padBottom = getPaddingBottom();
        int contentMax = Math.max(0, maxWidth - padLeft - padRight);

        int lineWidth = 0;
        int lineHeight = 0;
        int totalHeight = padTop + padBottom;
        int measuredWidth = 0;

        int childCount = getChildCount();
        for (int i = 0; i < childCount; i++) {
            View child = getChildAt(i);
            if (child == null || child.getVisibility() == GONE) {
                continue;
            }
            measureChild(child, widthMeasureSpec, heightMeasureSpec);
            int childW = child.getMeasuredWidth();
            int childH = child.getMeasuredHeight();
            int nextWidth = (lineWidth == 0) ? childW : (lineWidth + horizontalSpacing + childW);
            if (lineWidth > 0 && nextWidth > contentMax) {
                measuredWidth = Math.max(measuredWidth, lineWidth);
                totalHeight += lineHeight + verticalSpacing;
                lineWidth = childW;
                lineHeight = childH;
            } else {
                lineWidth = nextWidth;
                lineHeight = Math.max(lineHeight, childH);
            }
        }
        if (lineHeight > 0) {
            measuredWidth = Math.max(measuredWidth, lineWidth);
            totalHeight += lineHeight;
        }
        int finalWidth = (widthMode == MeasureSpec.EXACTLY)
                ? maxWidth : Math.min(maxWidth, measuredWidth + padLeft + padRight);
        setMeasuredDimension(resolveSize(finalWidth, widthMeasureSpec),
                resolveSize(totalHeight, heightMeasureSpec));
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int padLeft = getPaddingLeft();
        int padRight = getPaddingRight();
        int maxRight = (r - l) - padRight;

        int x = padLeft;
        int y = getPaddingTop();
        int lineHeight = 0;

        int childCount = getChildCount();
        for (int i = 0; i < childCount; i++) {
            View child = getChildAt(i);
            if (child == null || child.getVisibility() == GONE) {
                continue;
            }
            int childW = child.getMeasuredWidth();
            int childH = child.getMeasuredHeight();
            if (x > padLeft && x + childW > maxRight) {
                x = padLeft;
                y += lineHeight + verticalSpacing;
                lineHeight = 0;
            }
            child.layout(x, y, x + childW, y + childH);
            x += childW + horizontalSpacing;
            lineHeight = Math.max(lineHeight, childH);
        }
    }
}
