package com.udprdp.sender

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewConfiguration
import android.view.ViewTreeObserver
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.LinearLayout
import android.widget.ScrollView
import kotlin.math.roundToInt
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import android.view.animation.OvershootInterpolator

/** Edge-only elastic pull. Normal ScrollView touch handling remains responsible
 * for interception, multi-touch, nested controls, velocity and accessibility. */
internal class ElasticScrollView(context:Context):ScrollView(context) {
    var touchGeneration=0L
        private set
    private val limit=120f*resources.displayMetrics.density
    private var pull=0f
    private var gesture=false
    private val slop=ViewConfiguration.get(context).scaledTouchSlop
    private var downX=0f
    private var downY=0f
    private var shortPage=false
    private var shortDrag=false
    private var multiTouch=false
    private val accordionAnimators=mutableSetOf<ValueAnimator>()
    private val pausedForTouch=mutableSetOf<ValueAnimator>()

    fun trackAccordion(animation:ValueAnimator) { accordionAnimators.add(animation) }
    fun untrackAccordion(animation:ValueAnimator) {
        accordionAnimators.remove(animation);pausedForTouch.remove(animation)
    }
    private fun resumeAccordions() {
        val pending=pausedForTouch.toList()
        pausedForTouch.clear()
        pending.forEach { if(it.isStarted && it.isPaused)it.resume() }
    }

    private fun updatePull(child:View) {
        val magnitude=limit*(1f-exp(-abs(pull)*0.72f/limit))
        child.translationY=if(pull<0f)-magnitude else magnitude
    }

    override fun dispatchTouchEvent(event:MotionEvent):Boolean {
        val child=getChildAt(0)
        if(event.actionMasked==MotionEvent.ACTION_DOWN) {
            touchGeneration++
            // Stop layout changes before dispatching DOWN to a nested card. A tap
            // on a just-opened panel must retain the same hit target until UP.
            resumeAccordions()
            accordionAnimators.toList().forEach { animation ->
                if(animation.isStarted && !animation.isPaused) {
                    animation.pause();pausedForTouch.add(animation)
                }
            }
            gesture=true
            shortPage=!canScrollVertically(-1) && !canScrollVertically(1)
            shortDrag=false;multiTouch=false
            downX=event.x;downY=event.y
            child?.animate()?.cancel()
            val offset=child?.translationY ?: 0f
            val fraction=(abs(offset)/limit).coerceIn(0f,0.98f)
            pull=if(offset==0f)0f else -limit*ln(1f-fraction)/0.72f*(if(offset<0f)-1f else 1f)
        }
        if(event.actionMasked==MotionEvent.ACTION_POINTER_DOWN)multiTouch=true
        val handled=super.dispatchTouchEvent(event)
        if(event.actionMasked==MotionEvent.ACTION_UP || event.actionMasked==MotionEvent.ACTION_CANCEL) {
            resumeAccordions()
            gesture=false;pull=0f;shortDrag=false;shortPage=false
            if(child!=null && child.translationY!=0f) {
                if(ValueAnimator.areAnimatorsEnabled())child.animate().translationY(0f)
                    .setDuration(340L).setInterpolator(OvershootInterpolator(0.65f)).start()
                else child.translationY=0f
            }
        }
        return handled
    }

    // ScrollView may decline to intercept any drag when its scroll range is zero.
    // Intercept only vertical gestures after touch slop, leaving taps and sliders alone.
    private fun isShortVerticalDrag(event:MotionEvent):Boolean {
        if(!shortPage || multiTouch || !ValueAnimator.areAnimatorsEnabled())return false
        val dx=abs(event.x-downX);val dy=abs(event.y-downY)
        return dy>slop && dy>dx*1.15f
    }

    override fun onInterceptTouchEvent(event:MotionEvent):Boolean {
        if(!shortPage || !ValueAnimator.areAnimatorsEnabled())return super.onInterceptTouchEvent(event)
        // Clear native ScrollView drag state when crossing from a long page to a short one.
        if(event.actionMasked==MotionEvent.ACTION_DOWN || event.actionMasked==MotionEvent.ACTION_UP ||
            event.actionMasked==MotionEvent.ACTION_CANCEL)super.onInterceptTouchEvent(event)
        if(event.actionMasked==MotionEvent.ACTION_MOVE && isShortVerticalDrag(event)) {
            shortDrag=true
            return true
        }
        return false
    }

    override fun onTouchEvent(event:MotionEvent):Boolean {
        if(!shortPage || !ValueAnimator.areAnimatorsEnabled())return super.onTouchEvent(event)
        when(event.actionMasked) {
            MotionEvent.ACTION_DOWN -> return true
            MotionEvent.ACTION_MOVE -> {
                if(!shortDrag && isShortVerticalDrag(event))shortDrag=true
                if(shortDrag && !multiTouch) {
                    val dy=event.y-downY
                    pull=if(dy>=0f)(dy-slop).coerceAtLeast(0f) else (dy+slop).coerceAtMost(0f)
                    getChildAt(0)?.let { updatePull(it) }
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if(!shortDrag && !multiTouch)performClick()
                return true
            }
            else -> return true
        }
    }

    override fun performClick():Boolean=super.performClick()

    override fun overScrollBy(deltaX:Int,deltaY:Int,scrollX:Int,scrollY:Int,scrollRangeX:Int,
        scrollRangeY:Int,maxOverScrollX:Int,maxOverScrollY:Int,isTouchEvent:Boolean):Boolean {
        val child=getChildAt(0)
        if(!isTouchEvent || !gesture || child==null || !ValueAnimator.areAnimatorsEnabled())
            return super.overScrollBy(deltaX,deltaY,scrollX,scrollY,scrollRangeX,scrollRangeY,0,0,isTouchEvent)
        var remaining=deltaY
        // Reverse the elastic displacement before moving the real scroll position.
        if(pull*remaining>0f) {
            val consume=minOf(abs(remaining),abs(pull).roundToInt())
            val signed=if(remaining<0)-consume else consume
            pull-=signed;remaining-=signed
            if(abs(pull)<1f)pull=0f
        }
        val clamped=(scrollY+remaining).coerceIn(0,scrollRangeY.coerceAtLeast(0))
        val inside=clamped-scrollY
        val excess=remaining-inside
        if(excess!=0)pull=(pull-excess).coerceIn(-limit*5f,limit*5f)
        updatePull(child)
        return super.overScrollBy(deltaX,inside,scrollX,scrollY,scrollRangeX,scrollRangeY,0,0,isTouchEvent) || excess!=0
    }

    override fun onDetachedFromWindow() {
        getChildAt(0)?.let { it.animate().cancel();it.translationY=0f }
        resumeAccordions()
        gesture=false;pull=0f
        super.onDetachedFromWindow()
    }
}

/** Keep the content at its natural size while clipping the animated height.
 * This avoids reflowing text and illustrations on every intermediate frame. */
internal class AccordionPanel(context:Context):LinearLayout(context) {
    init { orientation=VERTICAL;clipChildren=true;clipToPadding=true }
    override fun onMeasure(widthMeasureSpec:Int,heightMeasureSpec:Int) {
        val fixed=layoutParams?.height ?: ViewGroup.LayoutParams.WRAP_CONTENT
        if(fixed>=0 && View.MeasureSpec.getMode(heightMeasureSpec)==View.MeasureSpec.EXACTLY) {
            super.onMeasure(widthMeasureSpec,View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED))
            setMeasuredDimension(measuredWidthAndState,View.MeasureSpec.getSize(heightMeasureSpec))
        } else super.onMeasure(widthMeasureSpec,heightMeasureSpec)
    }
}

/** Resize both panels on the same timeline; do not sequence hide/show
 * transitions. Move the selected heading towards the viewport top on the same timeline. */
internal class AccordionMotion {
    private var animator:ValueAnimator?=null
    private var animatorScroll:ElasticScrollView?=null
    private var releaseAnchor:(()->Unit)?=null
    private var settle:(()->Unit)?=null

    fun finish() {
        animator?.let { animatorScroll?.untrackAccordion(it);it.end() }
        animatorScroll=null
        settle?.invoke()
        settle=null;animator=null
        releaseAnchor?.invoke();releaseAnchor=null
    }

    private fun height(view:View):Int {
        if(view.visibility!=View.VISIBLE)return 0
        return view.height
    }
    private fun expandedHeight(view:View):Int {
        val parent=view.parent as ViewGroup
        val width=(parent.width-parent.paddingLeft-parent.paddingRight).coerceAtLeast(0)
        view.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED))
        return view.measuredHeight
    }
    private fun setHeight(view:View,h:Int) {
        val params=view.layoutParams
        if(params.height!=h){params.height=h;view.layoutParams=params}
    }
    private fun scrollFor(view:View):ElasticScrollView? {
        var parent=view.parent
        while(parent is View) {
            if(parent is ElasticScrollView)return parent
            parent=parent.parent
        }
        return null
    }
    private fun relativeY(anchor:View,scroll:View):Int {
        val a=IntArray(2);val b=IntArray(2)
        anchor.getLocationOnScreen(a);scroll.getLocationOnScreen(b)
        return a[1]-b[1]
    }

    fun show(panels:List<LinearLayout>,open:LinearLayout?,anchor:View?) {
        // Interrupt an in-flight transition without snapping to its old target.
        animator?.let { animatorScroll?.untrackAccordion(it);it.removeAllListeners();it.cancel() }
        animator=null;animatorScroll=null
        settle=null
        releaseAnchor?.invoke();releaseAnchor=null
        fun finalState() {
            panels.forEach {
                it.visibility=if(it===open)View.VISIBLE else View.GONE
                setHeight(it,ViewGroup.LayoutParams.WRAP_CONTENT)
            }
        }
        if(anchor==null || !anchor.isLaidOut || panels.any { (it.parent as View).width<=0 }) {
            finalState();return
        }
        val scroll=scrollFor(anchor)
        val y=scroll?.let{relativeY(anchor,it)} ?: 0
        val targetY=if(open!=null && scroll!=null)
            scroll.paddingTop+(8*anchor.resources.displayMetrics.density).roundToInt() else y
        val touch=scroll?.touchGeneration ?: -1L
        fun alignAfterLayout() {
            if(scroll==null || open==null)return
            val observer=scroll.viewTreeObserver
            val listener=object:ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw():Boolean {
                    if(observer.isAlive)observer.removeOnPreDrawListener(this)
                    releaseAnchor=null
                    if(anchor.isAttachedToWindow && scroll.touchGeneration==touch)
                        scroll.scrollTo(0,scroll.scrollY+relativeY(anchor,scroll)-targetY)
                    return true
                }
            }
            observer.addOnPreDrawListener(listener)
            releaseAnchor={if(observer.isAlive)observer.removeOnPreDrawListener(listener)}
        }
        if(!ValueAnimator.areAnimatorsEnabled()) {
            finalState();alignAfterLayout();return
        }
        val starts=panels.map(::height)
        val ends=panels.map { if(it===open)expandedHeight(it) else 0 }
        if(starts==ends){finalState();alignAfterLayout();return}
        panels.forEachIndexed { i,view ->
            if(starts[i]>0 || ends[i]>0) {
                setHeight(view,starts[i])
                view.visibility=View.VISIBLE
            } else view.visibility=View.GONE
        }
        var finished=false
        var progress=0f
        if(scroll!=null) {
            val observer=scroll.viewTreeObserver
            val listener=object:ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw():Boolean {
                    if(anchor.isAttachedToWindow && scroll.touchGeneration==touch) {
                        val desired=if(finished)targetY else (y+(targetY-y)*progress).roundToInt()
                        val delta=relativeY(anchor,scroll)-desired
                        if(delta!=0)scroll.scrollTo(0,scroll.scrollY+delta)
                    }
                    if(finished || scroll.touchGeneration!=touch) {
                        if(observer.isAlive)observer.removeOnPreDrawListener(this)
                        releaseAnchor=null
                    }
                    return true
                }
            }
            observer.addOnPreDrawListener(listener)
            releaseAnchor={if(observer.isAlive)observer.removeOnPreDrawListener(listener)}
        }
        settle={finalState();finished=true}
        animator=ValueAnimator.ofFloat(0f,1f).apply {
            duration=240L
            interpolator=AccelerateDecelerateInterpolator()
            addUpdateListener { animation ->
                val t=animation.animatedValue as Float
                progress=t
                panels.forEachIndexed { i,view ->
                    if(view.visibility==View.VISIBLE)setHeight(view,(starts[i]+(ends[i]-starts[i])*t).roundToInt())
                }
            }
            addListener(object:AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation:Animator) {
                    (animation as? ValueAnimator)?.let { animatorScroll?.untrackAccordion(it) }
                    animatorScroll=null
                    settle?.invoke();settle=null;animator=null
                }
            })
            animatorScroll=scroll
            scroll?.trackAccordion(this)
        }
        animator?.start()
    }
}
