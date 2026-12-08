package com.umainebiomechanicslab.gait_training_app.imus;

import android.content.Context;

import com.umainebiomechanicslab.gait_training_app.FileManager;
import com.umainebiomechanicslab.gait_training_app.FootStrideData;
import com.umainebiomechanicslab.gait_training_app.studymanagers.IMUManager;
import com.umainebiomechanicslab.gait_training_app.trials.Trial;
import com.umainebiomechanicslab.gait_training_app.userinterfaces.UserInterfaceWithIMU;
import com.xsens.dot.android.sdk.events.DotData;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Locale;

public class StreamingIMUWithFootDataAlgorithmForStrideCalculation extends StreamingIMU{

    private final String TAG = "StreamingIMUWithFootDataAlgorithmForStrideCalculation";

    protected final int MIN_SAMPLES_BETWEEN_PEAKS = 15;
    protected final int MIN_ANGLE_FOR_HEEL_STRIKE = 10;
    protected final int NUMBER_OF_CYCLES_UNTIL_STEADY_STATE = 10;
    protected final int PACKET_COUNTER_STEP_OFFSET = 100000;

    protected final double[] last5Angles;
    protected final DotData[] last3Samples;
    protected final int[] last2HeelStrikes;
    protected double trialCadenceSum;
    protected double trialStrideLengthSum;
    protected double trialStrideSpeedSum;
    protected int stepCounter;

    protected final ArrayList<FootStrideData> strides;
    protected FootStrideData currentStride;

    //Declare Trial object for the study
    protected Trial trial;

    public StreamingIMUWithFootDataAlgorithmForStrideCalculation(String nameOfIMU, Context context, IMUManager imuManager,
                                                                 UserInterfaceWithIMU userInterface, FileManager fileManager,
                                                                 int measurementMode) {

        super(nameOfIMU, context, imuManager, userInterface, fileManager, measurementMode);

        last5Angles = new double[5];
        last2HeelStrikes = new int[2];
        last3Samples = new DotData[3];

        trialCadenceSum = 0;
        trialStrideLengthSum = 0;
        trialStrideSpeedSum = 0;
        stepCounter = 0;

        Arrays.fill(last5Angles, 0);
        Arrays.fill(last2HeelStrikes, 0);
        Arrays.fill(last3Samples, null);

        strides = new ArrayList<>();
        currentStride = new FootStrideData(nameOfIMU, offsetEulerAngle);
    }

    protected void updateRecentAnglesArray(double newAngle, double[] recentAngles){

        //Advance all values of the recentAngles array one space (dropping the last one)
        for(int i = (recentAngles.length-1); i > 0; i--){
            recentAngles[i] = recentAngles[i-1];
        }

        //Set index 0 of recentAngles array to newAngle
        recentAngles[0] = newAngle;

    }

    protected void updateRecentSamplesArray(DotData newDotDataSample, DotData[] recentDotDataSample){

        //Advance all values of the recentAngles array one space (dropping the last one)
        for(int i = (recentDotDataSample.length-1); i > 0; i--){
            recentDotDataSample[i] = recentDotDataSample[i-1];
        }

        //Set index 0 of recentAngles array to newAngle
        recentDotDataSample[0] = newDotDataSample;

    }

    protected boolean isMaxPeak(double [] recentAngles, double threshold){
        int potentialPeakIndex = recentAngles.length/2;

        /*
         * A sample cannot be considered a heel strike unless it falls above a certain threshold.
         * This prevents a heel strike from being detected during slight movements when the subject
         * is standing still. The threshold we are using is 10 degrees, but this can be changed
         * if necessary.
         * */
        if(recentAngles[potentialPeakIndex] < threshold){
            return false;
        }

        for(int i = 1; i <= potentialPeakIndex; i++){
            if(recentAngles[potentialPeakIndex] < recentAngles[potentialPeakIndex+i]){
                return false;
            }
            else if(recentAngles[potentialPeakIndex] < recentAngles[potentialPeakIndex-i]){
                return false;
            }
        }

        return true;

    }

    @Override
    public void startTrial(String trialName, String timeStamp, Trial trial, int trialDurationMin, boolean logData) {

        strides.clear();
        currentStride = new FootStrideData(nameOfIMU, offsetEulerAngle);

        this.trial = trial;

        /*
         * Reset per-trial state so each trial's outputs start fresh. Without this, values carry
         * over from the previous trial. The important one is last2HeelStrikes: heel-strike
         * detection is gated on sampleCounter >= last2HeelStrikes[0] + MIN_SAMPLES_BETWEEN_PEAKS,
         * and sampleCounter restarts at 0 each trial, so a stale (large) last2HeelStrikes[0] from
         * the previous trial blocks ALL detection until the new trial's sample count climbs back
         * past it - which is why the foot rows (cadence, stride length, speed, heel-strike count)
         * appeared frozen at the start of a new trial. Resetting the counters/accumulators also
         * keeps the step count and averages correct per trial.
         */
        stepCounter = 0;
        trialCadenceSum = 0;
        trialStrideLengthSum = 0;
        trialStrideSpeedSum = 0;
        Arrays.fill(last2HeelStrikes, 0);
        Arrays.fill(last5Angles, 0);
        Arrays.fill(last3Samples, null);

        /*
         * After running the startTrial lines of code unique to a Streaming IMU with a data algorithm, run the
         * startTrial lines of code that all Streaming IMUs used (this is inherited from the parent StreamingIMU class
         * */
        super.startTrial(trialName, timeStamp, trial, trialDurationMin, logData);

    }

    @Override
    public void onDotDataChanged(String address, DotData dotData) {

        if (isAwaitingHeadingResetAfterMeasurementStart) {
            isAwaitingHeadingResetAfterMeasurementStart = false; // Consume the flag so this only runs once.
            fileManager.writeToLogFile(nameOfIMU + " is now measuring. Sending resetHeading command.");
            movellaDotDevice.resetHeading();
            return; // Exit here. We don't want to process this first data packet.
        }
        else if (isAwaitingHeadingRevertAfterMeasurementStart) {
            isAwaitingHeadingRevertAfterMeasurementStart = false; // Consume the flag so this only runs once.
            fileManager.writeToLogFile(nameOfIMU + " is now measuring. Sending revertHeading command.");
            movellaDotDevice.revertHeading();
            return; // Exit here. We don't want to process this first data packet.
        }

        if(trialName == null){
            return;
        }

        double eulerAngleX = dotData.getEuler()[0];

        //Diagnostic-only: capture the sensor's ground-truth clocks BEFORE the app
        //overwrites the packet counter below (Samsung desync investigation)
        logSyncDiagnostics(dotData);

        switch(trialName){
            case "HeadingReset":
            case "HeadingRevert":
                // Do nothing here. We are just waiting for the onDotHeadingChanged callback.
                break;
            case "Initialization":
                if (sampleCounter < (outputFrequency * offsetInitializationDurationSec)){
                    if ((sampleCounter % outputFrequency) == 0) {
                        userInterface.updateIMUDataOutput(nameOfIMU, "Initializing...");
                        //Log.d(TAG, "Initializing...");
                    }
                    trialAngleSum += eulerAngleX;
                } else if (sampleCounter == (outputFrequency * offsetInitializationDurationSec)){
                    offsetEulerAngle = trialAngleSum / (outputFrequency * offsetInitializationDurationSec);
                    userInterface.updateIMUDataOutput(nameOfIMU, String.format(Locale.US,"Initialized %.3f",offsetEulerAngle));
                    fileManager.writeToLogFile(nameOfIMU + " Initialized Angle Offset: " + offsetEulerAngle);
                    offsetAnglesInitialized = true;
                    stopOffsetInitialization();
                }
                break;
            case "Testing":
                if ((sampleCounter % (outputFrequency/3)) == 0) {
                    if (offsetAnglesInitialized) {
                        userInterface.updateIMUDataOutput(nameOfIMU, String.format(Locale.US,"%.3f",eulerAngleX - offsetEulerAngle));
                    } else {
                        userInterface.updateIMUDataOutput(nameOfIMU, ("*" + String.format(Locale.US,"%.3f",eulerAngleX)));
                    }
                }
                break;

            default:

                //Update the EulerX Value To The Offset Value
                eulerAngleX = eulerAngleX - offsetEulerAngle;

                //Set the packet counter to be the sample counter (may be changed in subsequent steps)
                dotData.setPacketCounter(sampleCounter);

                //Check to see that we haven't reached the end of the trial duration
                if (sampleCounter <= (outputFrequency * 60 * trialDurationMin)) {

                    //Update the last5Angles array to include the most recently measured angle
                    updateRecentAnglesArray(eulerAngleX, last5Angles);

                    //Update the last3Samples array to include the most recent dotData sample
                    updateRecentSamplesArray(dotData, last3Samples);

                    //Add sample to the current stride
                    currentStride.appendStrideDataSample(last3Samples[2]);

                    //Update the User Interface (time counter) if the sample falls on a whole number second
                    if ((sampleCounter % outputFrequency) == 0) {
                        userInterface.updateIMUDataOutput(nameOfIMU, String.format(Locale.US, "%d:%02d", (sampleCounter / outputFrequency / 60), ((sampleCounter / outputFrequency) % 60)));
                    }

                    //Check to see if there was Heel Strike in the most recent 3-sample window
                    if ((sampleCounter >= last2HeelStrikes[0] + MIN_SAMPLES_BETWEEN_PEAKS) && isMaxPeak(last5Angles, MIN_ANGLE_FOR_HEEL_STRIKE)){

                        //Update last2HeelStrikes[0] to the current sample, and make last2HeelStrikes[1] the previous heel strike sample
                        last2HeelStrikes[1] = last2HeelStrikes[0];
                        last2HeelStrikes[0] = sampleCounter-2;
                        double mostRecentCadence = 120 * (outputFrequency / ((double) (last2HeelStrikes[0] - last2HeelStrikes[1])));

                        //Increase the number of steps taken by 1
                        stepCounter++;

                        //Add currentStride to the strides ArrayList and start a new currentStride
                        strides.add(currentStride);
                        currentStride = new FootStrideData(nameOfIMU, offsetEulerAngle);
                        currentStride.appendStrideDataSample(last3Samples[2]);

                        //Update the packet counter to also show the number of steps taken
                        last3Samples[2].setPacketCounter((stepCounter * PACKET_COUNTER_STEP_OFFSET) + sampleCounter - 2);

                        //Record cadence for the per-stride CSV from the 2nd heel strike onward (the
                        //first stride has no previous heel strike to measure an interval against).
                        if(stepCounter >= 2){
                            //trial is null for non-recording modes (e.g. Familiarization); only record then.
                            if(trial != null){
                                trial.appendToGaitParameterArrayList(nameOfIMU, "Cadence", mostRecentCadence);
                            }

                            //Only steady-state strides count toward the trial average (unchanged)
                            if(stepCounter > NUMBER_OF_CYCLES_UNTIL_STEADY_STATE){
                                trialCadenceSum += mostRecentCadence;
                            }
                        }

                        //Record stride length & speed once at least 4 strides exist. The calculation
                        //uses three strides (previous/current/next) and must NOT use the very first
                        //list entry, which is the partial segment recorded before the first heel strike
                        //(feeding it to the speed calc crashes). Requiring >= 4 means the oldest stride
                        //used is a real stride. Only steady-state strides are added to the averages.
                        if(strides.size() >= 4){

                            final boolean countTowardAverage = (stepCounter > NUMBER_OF_CYCLES_UNTIL_STEADY_STATE);

                            SpeedCalculationFromFootIMU.calculateSpeed(strides.get(strides.size() - 2), strides.get(strides.size() - 3), strides.get(strides.size() - 1), new SpeedCalculationFromFootIMU.SpeedReturn() {
                                @Override
                                public void onSpeedCalculated(double[] strideLengthAndSpeed) {

                                    double strideLength = strideLengthAndSpeed[0];
                                    double strideSpeed = strideLengthAndSpeed[1];

                                    //trial is null for non-recording modes (e.g. Familiarization)
                                    if(trial != null){
                                        trial.appendToGaitParameterArrayList(nameOfIMU, "StrideLength", strideLength);
                                        trial.appendToGaitParameterArrayList(nameOfIMU, "WalkingSpeed", strideSpeed);
                                    }

                                    //Update the User Interface with the most recent stride length and speed
                                    userInterface.updateGaitParameterOutput("StrideLength", nameOfIMU, String.format(Locale.US, "%.3f", strideLength));
                                    userInterface.updateGaitParameterOutput("WalkingSpeed", nameOfIMU, String.format(Locale.US, "%.3f", strideSpeed));

                                    //Only steady-state strides are added to the average stride length and speed
                                    if(countTowardAverage){
                                        trialStrideLengthSum += strideLength;
                                        trialStrideSpeedSum += strideSpeed;
                                    }

                                }
                            });
                        }

                        //Update the User Interface with the most recent cadence and heel strike cycle count
                        userInterface.updateGaitParameterOutput("Cadence", nameOfIMU, String.format(Locale.US,"%.1f steps/min", mostRecentCadence));
                        userInterface.updateGaitParameterOutput("HeelStrikeCycleCount", nameOfIMU, String.valueOf(stepCounter));

                    }

                    //Update the Data Log File with the Latest Data Packet
                    dotLogFile.getDotLogger().update(last3Samples[2]);
                }

                //If we have reached the set trial duration, complete necessary UI and Trial Manager functions to complete trial
                else if (sampleCounter == (outputFrequency * 60 * trialDurationMin) + 1) {
                    double averageCadence = trialCadenceSum / (stepCounter - NUMBER_OF_CYCLES_UNTIL_STEADY_STATE);
                    double averageStrideLength = trialStrideLengthSum / (stepCounter - NUMBER_OF_CYCLES_UNTIL_STEADY_STATE);
                    double averageStrideSpeed = trialStrideSpeedSum / (stepCounter - NUMBER_OF_CYCLES_UNTIL_STEADY_STATE);

                    //Write the average PTE Angle and number of PTEs to the log file
                    fileManager.writeToLogFile(String.format(Locale.US,"%s %s Average Cadence: %.1f steps/min", nameOfIMU, trialName, averageCadence));
                    fileManager.writeToLogFile(String.format(Locale.US,"%s %s Average Stride Length: %.5f meters", nameOfIMU, trialName, averageStrideLength));
                    fileManager.writeToLogFile(String.format(Locale.US,"%s %s Average Speed: %.5f m/s", nameOfIMU, trialName, averageStrideSpeed));
                    fileManager.writeToLogFile(nameOfIMU + " " + trialName + " Steps Taken: " + stepCounter);

                    //Update the completed trial data in the Trial Manager
                    trial.updateCompletedTrialData(nameOfIMU, "StrideLength", averageStrideLength);
                    trial.updateCompletedTrialData(nameOfIMU, "WalkingSpeed", averageStrideSpeed);
                    trial.updateCompletedTrialData(nameOfIMU, "Cadence", averageCadence);
                    trial.updateCompletedTrialData(nameOfIMU, "HeelStrikeCycleCount", stepCounter);

                    //Update the User Interface to show that the trial is complete
                    userInterface.updateIMUDataOutput(nameOfIMU, "DONE");

                    //Update the Data Log File with the Latest Data Packet
                    dotLogFile.getDotLogger().update(last3Samples[1]);
                    dotLogFile.getDotLogger().update(last3Samples[0]);

                    strides.add(currentStride);

                }
                break;

        }

        //Increase the sample counter by 1
        sampleCounter++;

    }

    protected static class SpeedCalculationFromFootIMU implements Runnable{

        private final FootStrideData strideToBeProcessed, previousStride, nextStride;

        protected final SpeedReturn speedReturn;

        protected interface SpeedReturn{

            void onSpeedCalculated(double[] strideLengthAndSpeed);

        }

        public SpeedCalculationFromFootIMU(FootStrideData strideToBeProcessed, FootStrideData previousStride, FootStrideData nextStride, SpeedReturn speedReturn){

            this.strideToBeProcessed = strideToBeProcessed;
            this.previousStride = previousStride;
            this.nextStride = nextStride;
            this.speedReturn = speedReturn;

        }

        public static void calculateSpeed(FootStrideData strideToBeProcessed, FootStrideData previousStride, FootStrideData nextStride, SpeedReturn speedReturn){

            SpeedCalculationFromFootIMU speedCalculationFromFootIMU = new SpeedCalculationFromFootIMU(strideToBeProcessed, previousStride, nextStride, speedReturn);
            Thread thread = new Thread(speedCalculationFromFootIMU);
            thread.start();

        }

        @Override
        public void run(){

            //This runs on a background thread, so any uncaught exception here would crash the whole
            //app. Guard the calculation so a degenerate/early stride can never take the app down.
            try {
                previousStride.extractDesiredSampleData();
                strideToBeProcessed.extractDesiredSampleData();
                nextStride.extractDesiredSampleData();

                double[] strideLengthAndSpeed = strideToBeProcessed.getStrideSpeed(previousStride, nextStride);

                speedReturn.onSpeedCalculated(strideLengthAndSpeed);
            } catch (Exception e) {
                android.util.Log.e("SpeedCalculationFromFootIMU", "Skipping stride - speed calculation failed", e);
            }

        }


    }
}
