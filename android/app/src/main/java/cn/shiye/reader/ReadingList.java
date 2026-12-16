package cn.shiye.reader;

import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.ViewConfiguration;
import android.widget.ListView;

/** 横向接管后向行内按钮发送取消。使用屏幕坐标，避免列表自身平移影响手指距离。 */
final class ReadingList extends ListView {
    private final Main owner;
    private final ReadingPager pager;
    private final int slop;
    private float startX,startY;
    private boolean tracking,dragging,pulling,atTop;
    private VelocityTracker speed;
    ReadingList(Main m,ReadingPager p){
        super(m);owner=m;pager=p;
        slop=ViewConfiguration.get(m).getScaledTouchSlop();
    }
    @Override public boolean dispatchTouchEvent(MotionEvent e){
        int action=e.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN){
            pager.finish();
            if(owner.list!=this)return false;
            pulling=false;atTop=!canScrollVertically(-1)&&!owner.loading;
            tracking=true;dragging=false;startX=e.getRawX();startY=e.getRawY();
            if(speed==null)speed=VelocityTracker.obtain();else speed.clear();
        }
        float dx=e.getRawX()-startX,dy=e.getRawY()-startY;
        if(speed!=null){
            MotionEvent copy=MotionEvent.obtainNoHistory(e);
            copy.setLocation(e.getRawX(),e.getRawY());speed.addMovement(copy);copy.recycle();
        }
        if(action==MotionEvent.ACTION_POINTER_DOWN)tracking=false;
        if(tracking&&!dragging&&!pulling&&action==MotionEvent.ACTION_MOVE){
            if(Math.abs(dy)>slop&&Math.abs(dy)*1.35f>=Math.abs(dx)){
                if(atTop&&dy>0&&dy>Math.abs(dx)*1.1f)pulling=true;
                else tracking=false;
            }else if(Math.abs(dx)>slop&&Math.abs(dx)>Math.abs(dy)*1.35f)dragging=true;
            if(dragging||pulling){
                MotionEvent cancel=MotionEvent.obtain(e);cancel.setAction(MotionEvent.ACTION_CANCEL);
                super.dispatchTouchEvent(cancel);cancel.recycle();
            }
        }
        boolean end=action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL;
        float vx=0;
        if(end&&speed!=null){
            speed.computeCurrentVelocity(1000);vx=speed.getXVelocity();speed.recycle();speed=null;
        }
        if(pulling){
            if(end){
                pager.release(tracking&&action==MotionEvent.ACTION_UP&&dy*.55f>=owner.dp(54));
                pulling=false;tracking=false;
            }else pager.pull(dy);
            return true;
        }
        if(!dragging)return super.dispatchTouchEvent(e);
        if(end){
            dragging=false;
            boolean change=tracking&&action==MotionEvent.ACTION_UP&&Math.abs(dx)>Math.abs(dy)*1.15f
                    &&(Math.abs(dx)>getWidth()*.28f||Math.abs(dx)>owner.dp(32)&&
                        (Math.signum(dx)*vx>owner.dp(450)||e.getEventTime()-e.getDownTime()<220))
                    &&Math.signum(dx)*vx>-owner.dp(560);
            if(change)pager.drag(dx);
            pager.settle(change,Math.abs(vx));
            tracking=false;
        }else if(tracking)pager.drag(dx);
        return true;
    }
}
